package com.gr2.noc.incident.dto.create;

import com.gr2.noc.incident.enums.AlarmType;
import com.gr2.noc.incident.enums.Severity;
import jakarta.validation.constraints.NotBlank;
import lombok.Builder;

import java.time.Instant;

/**
 * Payload to attach a correlated alarm to an incident.
 */
@Builder
public record CreateAlarmRequest(
    String id,

    @NotBlank(message = "Device ID must not be blank")
    String deviceId,

    Instant timestamp,

    Severity severity,

    AlarmType alarmType,

    @NotBlank(message = "Fault code must not be blank")
    String faultCode,

    @NotBlank(message = "Message must not be blank")
    String message,

    Boolean isCurrentIncident
) {
}
