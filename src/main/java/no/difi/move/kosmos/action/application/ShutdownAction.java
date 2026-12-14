package no.difi.move.kosmos.action.application;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.move.kosmos.action.KosmosActionException;
import no.difi.move.kosmos.domain.HealthStatus;
import no.difi.move.kosmos.domain.application.Application;
import no.difi.move.kosmos.service.actuator.ActuatorService;
import no.difi.move.kosmos.service.launcher.LauncherService;
import no.difi.move.kosmos.service.mail.MailService;
import org.springframework.stereotype.Component;

import java.io.File;

@Component
@Slf4j
@RequiredArgsConstructor
public class ShutdownAction implements ApplicationAction {

    private final ActuatorService actuatorService;
    private final LauncherService launcherService;
    private final MailService mailService;

    @Override
    public Application apply(Application application) {
        log.trace("Calling ShutdownAction.apply() on application {}", application);
        if (needToShutdown(application) && !doShutdown()) {
            // a new version can not start while the old one runs, and the old one would answer its health check
            String currentVersion = application.getCurrent().getVersion();
            String latestVersion = application.getLatest().getVersion();
            String message = ("Integrasjonspunkt version %s is running and could not be stopped by KOSMOS, " +
                    "so version %s was not started. Stop the integrasjonspunkt process manually. KOSMOS starts " +
                    "version %s at the next synchronization, or when KOSMOS is restarted.")
                    .formatted(currentVersion, latestVersion, latestVersion);
            try {
                mailService.sendMail("Upgrade FAILED %s".formatted(jarName(application)), message);
            } catch (RuntimeException e) {
                log.warn("Could not send mail about the failed shutdown", e);
            }
            throw new KosmosActionException(message);
        }

        return application;
    }

    // same subject as the mail StartAction sends when the new version fails to start
    private static String jarName(Application application) {
        File jarFile = application.getLatest().getFile();
        return jarFile != null ? jarFile.getName() : "integrasjonspunkt " + application.getLatest().getVersion();
    }

    private boolean needToShutdown(Application application) {
        return application.getCurrent() != null
                && !application.isSameVersion()
                && actuatorService.getStatus() == HealthStatus.UP;
    }

    /**
     * @return true if the running version no longer answers the health check
     */
    private boolean doShutdown() {
        log.info("Shutdown running version");
        if (actuatorService.shutdown()) {
            return true;
        }
        // integrasjonspunkt 4.2.3 and later do not expose the shutdown endpoint
        log.warn("Shutdown through the shutdown endpoint failed, stopping the process instead");
        launcherService.stopIntegrasjonspunkt();
        if (actuatorService.getStatus() != HealthStatus.UP) {
            return true;
        }
        log.error("Shutdown failed, the running version is still up");
        return false;
    }
}

