package com.gr2.noc.incident.service;

import com.gr2.noc.incident.dto.create.CreateAlarmRequest;
import com.gr2.noc.incident.dto.create.CreateIncidentRequest;
import com.gr2.noc.incident.dto.get.AlarmDetails;
import com.gr2.noc.incident.dto.get.AlarmSummary;
import com.gr2.noc.incident.dto.get.IncidentDetails;
import com.gr2.noc.incident.dto.get.IncidentSummary;
import com.gr2.noc.incident.dto.update.UpdateIncidentStatusRequest;
import com.gr2.noc.incident.enums.AlarmType;
import com.gr2.noc.incident.enums.IncidentStatus;
import com.gr2.noc.incident.enums.Severity;
import com.gr2.noc.incident.model.Alarm;
import com.gr2.noc.incident.model.Incident;
import com.gr2.noc.incident.repository.AlarmRepository;
import com.gr2.noc.incident.repository.IncidentRepository;
import com.gr2.noc.incident.stream.NocEventStreamService;
import com.gr2.noc.incident.stream.NocStreamApplicationEvent;
import com.gr2.noc.incident.stream.NocStreamPayloads;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class IncidentServiceImpl implements IncidentService {

    private final IncidentRepository incidentRepository;
    private final AlarmRepository alarmRepository;
    private final ApplicationEventPublisher eventPublisher;

    @Override
    public List<IncidentSummary> getIncidents(IncidentStatus status, Severity severity) {
        List<Incident> incidents;
        if (status != null && severity != null) {
            incidents = incidentRepository.findByStatusAndSeverityOrderByCreatedAtDesc(status, severity);
        } else if (status != null) {
            incidents = incidentRepository.findByStatusOrderByCreatedAtDesc(status);
        } else if (severity != null) {
            incidents = incidentRepository.findBySeverityOrderByCreatedAtDesc(severity);
        } else {
            incidents = incidentRepository.findAllByOrderByCreatedAtDesc();
        }
        return incidents.stream().map(IncidentSummary::from).toList();
    }

    @Override
    public IncidentDetails getIncidentById(String id) {
        if (id == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Incident id is required");
        }
        return incidentRepository.findById(id)
                .map(IncidentDetails::from)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Incident not found with ID: " + id));
    }

    @Override
    @Transactional
    public IncidentDetails createIncident(CreateIncidentRequest request) {
        String requestedId = request.id();
        if (requestedId == null || requestedId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Incident id is required");
        }
        if (incidentRepository.existsById(requestedId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Incident already exists with ID: " + requestedId);
        }

        Incident incident = Incident.builder()
                .id(requestedId)
                .title(request.title())
                .description(request.description())
                .status(request.status() != null ? request.status() : IncidentStatus.OPEN)
                .severity(request.severity())
                .region(request.region())
                .primaryDeviceId(request.primaryDeviceId())
                .openedAt(request.openedAt() != null ? request.openedAt() : Instant.now())
                .build();
        if (incident == null) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create incident");
        }

        if (request.alarms() != null && !request.alarms().isEmpty()) {
            Set<String> seenAlarmIds = new HashSet<>();
            for (CreateAlarmRequest alarmRequest : request.alarms()) {
                incident.addAlarm(buildAlarm(incident, alarmRequest, seenAlarmIds));
            }
        }

        Incident saved = incidentRepository.save(incident);
        eventPublisher.publishEvent(new NocStreamApplicationEvent(
                NocEventStreamService.EVENT_INCIDENT_CREATED,
                new NocStreamPayloads.IncidentStreamPayload(
                        NocEventStreamService.EVENT_INCIDENT_CREATED,
                        IncidentSummary.from(saved)
                )
        ));
        return IncidentDetails.from(saved);
    }

    @Override
    @Transactional
    public IncidentDetails updateIncidentStatus(String id, UpdateIncidentStatusRequest request) {
        if (id == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Incident id is required");
        }
        Incident incident = incidentRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Incident not found with ID: " + id));

        incident.setStatus(request.status());
        if (request.status() == IncidentStatus.RESOLVED) {
            if (incident.getResolvedAt() == null) {
                incident.setResolvedAt(Instant.now());
            }
        } else {
            incident.setResolvedAt(null);
        }

        Incident saved = incidentRepository.save(incident);
        eventPublisher.publishEvent(new NocStreamApplicationEvent(
                NocEventStreamService.EVENT_INCIDENT_UPDATED,
                new NocStreamPayloads.IncidentStreamPayload(
                        NocEventStreamService.EVENT_INCIDENT_UPDATED,
                        IncidentSummary.from(saved)
                )
        ));
        return IncidentDetails.from(saved);
    }

    @Override
    public List<AlarmSummary> getAlarmsByIncidentId(String id) {
        if (id == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Incident id is required");
        }
        if (!incidentRepository.existsById(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Incident not found with ID: " + id);
        }
        return alarmRepository.findByIncidentIdOrderByTimestampDesc(id)
                .stream()
                .map(AlarmSummary::from)
                .toList();
    }

    @Override
    @Transactional
    public AlarmDetails addAlarm(String incidentId, CreateAlarmRequest request) {
        if (incidentId == null || incidentId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Incident id is required");
        }
        if (request == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Alarm payload is required");
        }
        Incident incident = incidentRepository.findById(incidentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Incident not found with ID: " + incidentId));

        Alarm alarm = buildAlarm(incident, request, new HashSet<>());
        Alarm saved = alarmRepository.save(alarm);
        incident.addAlarm(saved);
        eventPublisher.publishEvent(new NocStreamApplicationEvent(
                NocEventStreamService.EVENT_ALARM_ADDED,
                new NocStreamPayloads.IncidentAlarmStreamPayload(
                        incident.getId(),
                        AlarmSummary.from(saved)
                )
        ));
        return AlarmDetails.from(saved);
    }

    @Override
    public AlarmDetails getAlarmDetails(String id, String alarmId) {
        return alarmRepository.findByIdAndIncidentId(alarmId, id)
                .map(AlarmDetails::from)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Alarm '" + alarmId + "' not found under incident '" + id + "'"
                ));
    }

    private Alarm buildAlarm(Incident incident, CreateAlarmRequest request, Set<String> seenAlarmIds) {
        String alarmId = resolveAlarmId(request.id(), seenAlarmIds);
        Severity fallbackSeverity = incident.getSeverity() != null ? incident.getSeverity() : Severity.WARNING;
        Instant fallbackTimestamp = incident.getOpenedAt() != null ? incident.getOpenedAt() : Instant.now();

        return Alarm.builder()
                .id(alarmId)
                .incident(incident)
                .deviceId(request.deviceId())
                .timestamp(request.timestamp() != null ? request.timestamp() : fallbackTimestamp)
                .severity(request.severity() != null ? request.severity() : fallbackSeverity)
                .alarmType(request.alarmType() != null ? request.alarmType() : AlarmType.FAULT_CODE)
                .faultCode(request.faultCode())
                .message(request.message())
                .isCurrentIncident(!Boolean.FALSE.equals(request.isCurrentIncident()))
                .build();
    }

    private String resolveAlarmId(String requestedId, Set<String> seenAlarmIds) {
        if (requestedId != null && !requestedId.isBlank()) {
            String trimmed = requestedId.trim();
            if (!seenAlarmIds.add(trimmed) || alarmRepository.existsById(trimmed)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Alarm already exists with ID: " + trimmed);
            }
            return trimmed;
        }
        String candidate;
        do {
            candidate = "ALM-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        } while (!seenAlarmIds.add(candidate) || alarmRepository.existsById(candidate));
        return candidate;
    }
}
