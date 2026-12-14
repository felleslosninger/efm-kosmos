Feature: Synchronization - Shutdown failed

  # integrasjonspunkt 4.2.3 and later do not expose /manage/shutdown, and here the running version was not
  # started by KOSMOS, so there is no process KOSMOS can stop either
  Background:
    Given a "GET" request to "/manage/info" will respond with status "200" and the following "application/vnd.spring-boot.actuator.v1+json;charset=UTF-8"
    """
    {
        "build": {
                      "version": "1.7.92-SNAPSHOT",
                      "artifact": "integrasjonspunkt",
                      "name": "Meldingsutveksling Integrasjonspunkt",
                      "group": "no.difi.meldingsutveksling",
                      "time": "2021-02-23T14:23:09.751Z"
                  }
    }
    """
    And the "integrasjonspunkt-1.7.92-SNAPSHOT.jar" exists as a copy of "/cucumber/success.jar"
    And the latest integrasjonspunkt version is "2.2.1"
    And the early bird setting is not activated
    And the supported major version is "2"
    And a "GET" request to "/felleslosninger/efm-integrasjonspunkt/releases/download/2.2.1/integrasjonspunkt-2.2.1.jar" will respond with status "200" and the following "application/java-archive" in "/cucumber/success.jar"
    And a "GET" request to "/felleslosninger/efm-integrasjonspunkt/releases/download/2.2.1/integrasjonspunkt-2.2.1.jar.sha1" will respond with status "200" and the following "application/octet-stream"
    """
    39ba01879f7ededa62f7e5129f140089795e05bc
    """
    And a "GET" request to "/felleslosninger/efm-integrasjonspunkt/releases/download/2.2.1/integrasjonspunkt-2.2.1.jar.md5" will respond with status "200" and the following "application/octet-stream"
    """
    e343ab4e4151f822331e7f5998b26ecc
    """
    And a "GET" request to "/felleslosninger/efm-integrasjonspunkt/releases/download/2.2.1/integrasjonspunkt-2.2.1.jar.asc" will respond with status "200" and the following "text/plain" in "/cucumber/success.jar.asc"
    And a "GET" request to "/manage/health" will respond with status "200" and the following "application/vnd.spring-boot.actuator.v1+json;charset=UTF-8"
    """
    {
        "status": "UP"
    }
    """

  Scenario: The running version can not be stopped
    Given the synchronization handler is triggered
    Then no JAR is launched
    And an email is sent with subject "Upgrade FAILED integrasjonspunkt-2.2.1.jar" and content containing:
    """
    Integrasjonspunkt version 1.7.92-SNAPSHOT is running and could not be stopped by KOSMOS
    """
