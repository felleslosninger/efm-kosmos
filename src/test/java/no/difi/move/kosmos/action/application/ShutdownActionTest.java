package no.difi.move.kosmos.action.application;

import no.difi.move.kosmos.domain.HealthStatus;
import no.difi.move.kosmos.domain.application.Application;
import no.difi.move.kosmos.domain.application.ApplicationMetadata;
import no.difi.move.kosmos.action.KosmosActionException;
import no.difi.move.kosmos.service.actuator.ActuatorService;
import no.difi.move.kosmos.service.launcher.LauncherService;
import no.difi.move.kosmos.service.mail.MailService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
public class ShutdownActionTest {

    @InjectMocks
    private ShutdownAction target;

    @Mock
    private ActuatorService actuatorServiceMock;
    @Mock
    private LauncherService launcherServiceMock;
    @Mock
    private MailService mailServiceMock;
    @Mock
    private Application applicationMock;

    @Test
    public void apply_applicationArgumentIsNull_shouldThrow() {
        assertThrows(NullPointerException.class,
                () -> target.apply(null));
    }

    @Test
    public void apply_currentVersionIsLatest_shouldNotShutdown() {
        given(applicationMock.getCurrent())
                .willReturn(new ApplicationMetadata().setVersion("old"));
        given(applicationMock.isSameVersion()).willReturn(true);

        assertThat(target.apply(applicationMock)).isSameAs(applicationMock);

        verify(actuatorServiceMock, never()).shutdown();
    }

    @Test
    public void apply_currentVersionIsOldAndHealthStatusIsUp_shouldShutdown() {
        given(applicationMock.getCurrent())
                .willReturn(new ApplicationMetadata().setVersion("old"));
        given(applicationMock.isSameVersion()).willReturn(false);
        given(actuatorServiceMock.getStatus()).willReturn(HealthStatus.UP);
        given(actuatorServiceMock.shutdown()).willReturn(true);

        assertThat(target.apply(applicationMock)).isSameAs(applicationMock);

        verify(actuatorServiceMock).shutdown();
        verify(launcherServiceMock, never()).stopIntegrasjonspunkt();
        verifyNoInteractions(mailServiceMock);
    }

    @Test
    public void apply_shutdownEndpointFails_shouldStopTheProcess() {
        given(applicationMock.getCurrent())
                .willReturn(new ApplicationMetadata().setVersion("old"));
        given(applicationMock.isSameVersion()).willReturn(false);
        // up before the shutdown, down after the process has been stopped
        given(actuatorServiceMock.getStatus()).willReturn(HealthStatus.UP, HealthStatus.UNKNOWN);
        given(actuatorServiceMock.shutdown()).willReturn(false);
        given(launcherServiceMock.stopIntegrasjonspunkt()).willReturn(true);

        assertThat(target.apply(applicationMock)).isSameAs(applicationMock);

        verify(launcherServiceMock).stopIntegrasjonspunkt();
        verifyNoInteractions(mailServiceMock);
    }

    @Test
    public void apply_runningVersionCanNotBeStopped_shouldSendMailAndAbort() {
        given(applicationMock.getCurrent())
                .willReturn(new ApplicationMetadata().setVersion("v4.2.5"));
        given(applicationMock.getLatest())
                .willReturn(new ApplicationMetadata().setVersion("v4.3.1"));
        given(applicationMock.isSameVersion()).willReturn(false);
        given(actuatorServiceMock.getStatus()).willReturn(HealthStatus.UP);
        given(actuatorServiceMock.shutdown()).willReturn(false);
        given(launcherServiceMock.stopIntegrasjonspunkt()).willReturn(false);

        assertThatThrownBy(() -> target.apply(applicationMock))
                .isInstanceOf(KosmosActionException.class)
                .hasMessageContaining("version v4.2.5 is running and could not be stopped")
                .hasMessageContaining("version v4.3.1 was not started");

        verify(mailServiceMock).sendMail(eq("Upgrade FAILED integrasjonspunkt v4.3.1"),
                contains("Stop the integrasjonspunkt process manually"));
    }

    @Test
    public void apply_runningVersionCanNotBeStoppedAndMailFails_shouldStillAbort() {
        given(applicationMock.getCurrent())
                .willReturn(new ApplicationMetadata().setVersion("v4.2.5"));
        given(applicationMock.getLatest())
                .willReturn(new ApplicationMetadata().setVersion("v4.3.1"));
        given(applicationMock.isSameVersion()).willReturn(false);
        given(actuatorServiceMock.getStatus()).willReturn(HealthStatus.UP);
        given(actuatorServiceMock.shutdown()).willReturn(false);
        willThrow(new IllegalStateException("smtp down")).given(mailServiceMock).sendMail(any(), any());

        assertThatThrownBy(() -> target.apply(applicationMock))
                .isInstanceOf(KosmosActionException.class);
    }

    @Test
    public void apply_currentVersionIsOldAndHealthStatusIsDown_shouldNotShutdwon() {
        given(applicationMock.getCurrent())
                .willReturn(new ApplicationMetadata().setVersion("old"));
        given(applicationMock.isSameVersion()).willReturn(false);
        given(actuatorServiceMock.getStatus()).willReturn(HealthStatus.DOWN);

        assertThat(target.apply(applicationMock)).isSameAs(applicationMock);

        verify(actuatorServiceMock, never()).shutdown();
    }
}
