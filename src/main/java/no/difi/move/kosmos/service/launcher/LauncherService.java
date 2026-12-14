package no.difi.move.kosmos.service.launcher;

import no.difi.move.kosmos.service.launcher.dto.LaunchResult;

import java.io.File;

public interface LauncherService {

    /**
     * Starts the JAR file, but only if it can be verified against the signature for the version.
     */
    LaunchResult launchIntegrasjonspunkt(String version, File jarFile);

    /**
     * Stops the integrasjonspunkt process that KOSMOS started, also when it was started before KOSMOS was restarted.
     * The process is asked to shut down, and killed if it does not.
     *
     * @return true if a process started by KOSMOS was found and is confirmed to have exited
     */
    boolean stopIntegrasjonspunkt();
}
