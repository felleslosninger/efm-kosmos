package no.difi.move.kosmos.domain;

import lombok.Builder;

@Builder
public record VersionInfo(boolean resolved, String version) {}
