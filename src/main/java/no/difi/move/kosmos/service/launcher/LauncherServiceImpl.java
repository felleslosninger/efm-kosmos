package no.difi.move.kosmos.service.launcher;

import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import no.difi.move.kosmos.action.KosmosActionException;
import no.difi.move.kosmos.config.KosmosProperties;
import no.difi.move.kosmos.domain.HealthStatus;
import no.difi.move.kosmos.service.actuator.ActuatorService;
import no.difi.move.kosmos.service.codesigner.JarVerifier;
import no.difi.move.kosmos.service.launcher.dto.LaunchResult;
import no.difi.move.kosmos.service.launcher.dto.LaunchStatus;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
@Slf4j
@RequiredArgsConstructor
public class LauncherServiceImpl implements LauncherService {

    private static final Duration OUTPUT_DRAIN_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration FORCED_STOP_TIMEOUT = Duration.ofSeconds(10);
    /**
     * Holds the process id and start time of the application started by KOSMOS, so that the process can be found
     * and stopped also after KOSMOS itself has been restarted.
     */
    static final String PID_FILE_NAME = "integrasjonspunkt.pid";
    // the reported start time moves when the system clock is stepped, and a reused process id never starts this close
    private static final long START_TIME_TOLERANCE_IN_MS = 5000;

    private final KosmosProperties properties;
    private final ActuatorService actuatorService;
    private final EnvironmentService environmentService;
    private final JarVerifier jarVerifier;

    /**
     * How long a process gets to shut down after a termination request before it is killed.
     */
    Duration gracefulStopTimeout = Duration.ofSeconds(10);

    /**
     * How long a running version gets to shut down before an upgrade. Longer than {@link #gracefulStopTimeout},
     * so that integrasjonspunktet can finish what it is doing (Spring gives each shutdown phase 30 seconds).
     */
    Duration upgradeStopTimeout = Duration.ofSeconds(60);

    private Process process;

    @Override
    public LaunchResult launchIntegrasjonspunkt(String version, File jarFile) {
        String jarPath = jarFile.getAbsolutePath();
        log.info("Starting application: {}", jarPath);
        byte[] verifiedDigest;
        try {
            // verify right before starting, the file may have been replaced since it was downloaded and validated
            verifiedDigest = jarVerifier.verify(version, jarFile);
        } catch (KosmosActionException e) {
            log.error("The application will not be started", e);
            return new LaunchResult()
                    .setJarPath(jarPath)
                    .setStatus(LaunchStatus.FAILED)
                    .setStartupLog("The application was not started. " + JarVerifier.describe(e));
        }

        Process previousProcess = process;
        LaunchResult launchResult = launch(jarPath);

        // the JVM reads the file while starting, so it must still have the verified content
        if (!jarVerifier.isUnchanged(jarFile, verifiedDigest)) {
            log.error("{} was changed after it was verified, the application will be stopped", jarPath);
            // only stop the process started here, never one that was running before
            boolean stopped = process == previousProcess || stop(process.toHandle(), gracefulStopTimeout);
            String outcome = stopped
                    ? "and the application has been stopped"
                    : "but the application could not be stopped and may still be running";
            launchResult
                    .setStatus(LaunchStatus.FAILED)
                    .setStartupLog("%s was changed after it was verified, %s.%n%s"
                            .formatted(jarPath, outcome, Objects.toString(launchResult.getStartupLog(), "")));
        }
        return launchResult;
    }

    @Override
    public boolean stopIntegrasjonspunkt() {
        Optional<ProcessHandle> startedProcess = findStartedProcess();
        if (startedProcess.isEmpty()) {
            log.info("Found no running application process started by KOSMOS");
            return false;
        }
        ProcessHandle processToStop = startedProcess.get();
        log.info("Stopping application process {}", processToStop.pid());
        boolean stopped = stop(processToStop, upgradeStopTimeout);
        if (stopped) {
            deletePidFile();
        }
        return stopped;
    }

    private Optional<ProcessHandle> findStartedProcess() {
        if (process != null && process.isAlive()) {
            return Optional.of(process.toHandle());
        }
        // the application keeps running when KOSMOS is restarted, and is then only known through the pid file
        return readPidFile();
    }

    private Path pidFile() {
        return Path.of(properties.getIntegrasjonspunkt().getHome(), PID_FILE_NAME);
    }

    private void writePidFile(Process startedProcess) {
        try {
            ProcessHandle handle = startedProcess.toHandle();
            String startTime = handle.info().startInstant()
                    .map(instant -> Long.toString(instant.toEpochMilli()))
                    .orElse("");
            Files.writeString(pidFile(), "%d%n%s%n".formatted(handle.pid(), startTime));
        } catch (IOException | RuntimeException e) {
            log.warn("Could not write {}, the application can not be stopped by KOSMOS after KOSMOS has been restarted",
                    PID_FILE_NAME, e);
        }
    }

    /**
     * Process ids are reused, so the process is only returned when it also has the recorded start time.
     */
    private Optional<ProcessHandle> readPidFile() {
        Path pidFile = pidFile();
        if (!Files.isRegularFile(pidFile)) {
            return Optional.empty();
        }
        try {
            List<String> lines = Files.readAllLines(pidFile);
            long pid = Long.parseLong(lines.get(0).trim());
            long startTime = Long.parseLong(lines.get(1).trim());
            return ProcessHandle.of(pid)
                    // never KOSMOS itself, whatever the file says
                    .filter(handle -> handle.pid() != ProcessHandle.current().pid())
                    .filter(ProcessHandle::isAlive)
                    .filter(handle -> handle.info().startInstant()
                            .map(Instant::toEpochMilli)
                            .filter(actual -> Math.abs(actual - startTime) <= START_TIME_TOLERANCE_IN_MS)
                            .isPresent());
        } catch (IOException | RuntimeException e) {
            log.warn("Could not read {}", pidFile, e);
            return Optional.empty();
        }
    }

    private void deletePidFile() {
        try {
            Files.deleteIfExists(pidFile());
        } catch (IOException e) {
            log.debug("Could not delete {}", PID_FILE_NAME, e);
        }
    }

    @SneakyThrows(InterruptedException.class)
    private LaunchResult launch(String jarPath) {

        if ((process != null) && process.isAlive()) {
            log.warn("Previous application had not completely shut down yet, this might prevent new version to start when using H2 database.");
        }

        LaunchResult launchResult = new LaunchResult()
                .setJarPath(jarPath);

        StartupLog startupLog = new StartupLog(properties.getIntegrasjonspunkt().isIncludeLog());
        try {
            log.debug("Starting application in {}", jarPath);

            ProcessBuilder processBuilder = new ProcessBuilder(List.of(
                    "java", "-jar", jarPath,
                    "--management.endpoint.shutdown.enabled=true",
                    "--app.logger.enableSSL=false",
                    "--spring.profiles.active=" + properties.getIntegrasjonspunkt().getProfile()))
                    .directory(new File(properties.getIntegrasjonspunkt().getHome()))
                    .redirectErrorStream(true);
            applyEnvironment(processBuilder.environment(), environmentService.getChildProcessEnvironment());

            process = processBuilder.start();
            writePidFile(process);
            Thread outputReader = Thread.ofPlatform()
                    .name("integrasjonspunkt-output")
                    .daemon(true)
                    .start(readOutput(process, startupLog));

            LaunchStatus launchStatus = waitForStartup(process);
            if (!process.isAlive()) {
                // the process has ended, make sure the startup log contains all of its output
                outputReader.join(OUTPUT_DRAIN_TIMEOUT);
            }
            startupLog.stopRecording();
            launchResult
                    .setStatus(launchStatus)
                    .setStartupLog(startupLog.getLog());
        } catch (IOException e) {
            log.error("Failed to launch process", e);
            launchResult
                    .setStatus(LaunchStatus.FAILED)
                    .setStartupLog(e.getLocalizedMessage());
        }

        return launchResult;
    }

    private static Runnable readOutput(Process process, StartupLog startupLog) {
        return () -> startupLog.consume(process.getInputStream());
    }

    /**
     * Applies the given variables to the child process environment. A {@code null} value removes the variable.
     */
    static void applyEnvironment(Map<String, String> target, Map<String, String> variables) {
        variables.forEach((name, value) -> {
            if (value == null) {
                target.remove(name);
            } else {
                target.put(name, value);
            }
        });
    }

    private LaunchStatus waitForStartup(Process startedProcess) throws InterruptedException {
        int pollIntervalInMs = properties.getLaunchPollIntervalInMs();
        int timeoutInMs = properties.getLaunchTimeoutInMs();
        log.debug("Waiting {} ms for startup with timeout after {}", pollIntervalInMs, timeoutInMs);
        long start = System.currentTimeMillis();

        while (true) {
            log.info("Waiting for health check to pass");
            Thread.sleep(pollIntervalInMs);
            if (actuatorService.getStatus() == HealthStatus.UP) {
                log.info("Application started successfully!");
                return LaunchStatus.SUCCESS;
            }
            if (!startedProcess.isAlive()) {
                log.error("Application failed during startup!");
                return LaunchStatus.FAILED;
            }
            if (System.currentTimeMillis() - start >= timeoutInMs) {
                log.error("Application failed to start in " + timeoutInMs + "ms!");
                stop(startedProcess.toHandle(), gracefulStopTimeout);
                return LaunchStatus.FAILED;
            }
        }
    }

    /**
     * Asks the process to shut down, and kills it if it has not exited within the given timeout.
     * {@link Process#destroy()} only requests termination, and a shutdown hook can keep the JVM running.
     *
     * @return true if the process is confirmed to have exited
     */
    @SneakyThrows(InterruptedException.class)
    private boolean stop(ProcessHandle processToStop, Duration gracefulTimeout) {
        if (!processToStop.isAlive()) {
            return true;
        }
        processToStop.destroy();
        if (awaitExit(processToStop, gracefulTimeout)) {
            return true;
        }
        log.warn("Process {} did not exit within {}, killing it", processToStop.pid(), gracefulTimeout);
        processToStop.destroyForcibly();
        if (awaitExit(processToStop, FORCED_STOP_TIMEOUT)) {
            return true;
        }
        log.error("Process {} could not be stopped", processToStop.pid());
        return false;
    }

    private static boolean awaitExit(ProcessHandle processHandle, Duration timeout) throws InterruptedException {
        try {
            processHandle.onExit().get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return true;
        } catch (TimeoutException e) {
            return false;
        } catch (ExecutionException e) {
            return !processHandle.isAlive();
        }
    }

}
