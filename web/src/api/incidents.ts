import { apiClient } from './client'

export type IncidentStatus =
  | 'OPEN'
  | 'PRIORITIZED'
  | 'INVESTIGATING'
  | 'MITIGATED'
  | 'RESOLVED'

export type Severity = 'INFO' | 'WARNING' | 'ERROR' | 'CRITICAL'

export type AlarmType = 'FAULT_CODE' | 'RULE_BASED'

export interface AlarmSummary {
  id: string
  deviceId: string
  timestamp: string
  severity: Severity
  alarmType: AlarmType
  faultCode: string
  message: string
  isCurrentIncident: boolean
}

export interface IncidentSummary {
  id: string
  title: string
  status: IncidentStatus
  severity: Severity
  region: string
  primaryDeviceId: string
  openedAt: string
  alarmCount: number
}

export interface IncidentDetails {
  id: string
  title: string
  description: string
  status: IncidentStatus
  severity: Severity
  region: string
  primaryDeviceId: string
  openedAt: string
  resolvedAt?: string | null
  alarmCount: number
  alarms: AlarmSummary[]
  createdAt: string
  updatedAt: string
}

export interface GetIncidentsParams {
  status?: IncidentStatus
  severity?: Severity
}

/**
 * Retrieve all incidents, optionally filtered by status and severity.
 */
export async function getIncidents(params?: GetIncidentsParams): Promise<IncidentSummary[]> {
  const response = await apiClient.get<IncidentSummary[]>('/incidents', { params })
  return response.data
}

/**
 * Retrieve comprehensive incident details by ID.
 */
export async function getIncidentById(id: string): Promise<IncidentDetails> {
  const response = await apiClient.get<IncidentDetails>(`/incidents/${id}`)
  return response.data
}

/**
 * Retrieve alarms associated with a specific incident.
 */
export async function getAlarmsByIncidentId(id: string): Promise<AlarmSummary[]> {
  const response = await apiClient.get<AlarmSummary[]>(`/incidents/${id}/alarms`)
  return response.data
}

export interface IncidentStreamPayload {
  eventType: string
  incident: IncidentSummary
}

export interface IncidentAlarmStreamPayload {
  incidentId: string
  alarm: AlarmSummary
}

export interface TopologyChangeStreamPayload {
  targetType: string
  targetId: string
  status: string
}

export interface TelemetryStreamPayload {
  deviceId: string
  snapshot: Record<string, unknown>
}

export interface NocStreamHandlers {
  onConnectionChange?: (connected: boolean) => void
  onIncidentCreated?: (payload: IncidentStreamPayload) => void
  onIncidentUpdated?: (payload: IncidentStreamPayload) => void
  onAlarmAdded?: (payload: IncidentAlarmStreamPayload) => void
  onTopologyUpdated?: (payload: TopologyChangeStreamPayload) => void
  onTelemetryUpdated?: (payload: TelemetryStreamPayload) => void
}

/**
 * Subscribe to real-time global NOC SSE updates (incidents, alarms, topology, telemetry).
 */
export function subscribeIncidentStream(handlers: NocStreamHandlers): () => void {
  const eventSource = new EventSource('/api/incidents/stream', { withCredentials: true })

  const parseJson = <T,>(raw: string): T | null => {
    try {
      return JSON.parse(raw) as T
    } catch {
      return null
    }
  }

  const handleConnected = () => {
    handlers.onConnectionChange?.(true)
  }

  const handleIncidentCreated = (messageEvent: MessageEvent<string>) => {
    const payload = parseJson<IncidentStreamPayload>(messageEvent.data)
    if (payload) {
      handlers.onIncidentCreated?.(payload)
    }
  }

  const handleIncidentUpdated = (messageEvent: MessageEvent<string>) => {
    const payload = parseJson<IncidentStreamPayload>(messageEvent.data)
    if (payload) {
      handlers.onIncidentUpdated?.(payload)
    }
  }

  const handleAlarmAdded = (messageEvent: MessageEvent<string>) => {
    const payload = parseJson<IncidentAlarmStreamPayload>(messageEvent.data)
    if (payload) {
      handlers.onAlarmAdded?.(payload)
    }
  }

  const handleTopologyUpdated = (messageEvent: MessageEvent<string>) => {
    const payload = parseJson<TopologyChangeStreamPayload>(messageEvent.data)
    if (payload) {
      handlers.onTopologyUpdated?.(payload)
    }
  }

  const handleTelemetryUpdated = (messageEvent: MessageEvent<string>) => {
    const payload = parseJson<TelemetryStreamPayload>(messageEvent.data)
    if (payload) {
      handlers.onTelemetryUpdated?.(payload)
    }
  }

  eventSource.addEventListener('connected', handleConnected)
  eventSource.addEventListener('incident-created', handleIncidentCreated as EventListener)
  eventSource.addEventListener('incident-updated', handleIncidentUpdated as EventListener)
  eventSource.addEventListener('alarm-added', handleAlarmAdded as EventListener)
  eventSource.addEventListener('topology-updated', handleTopologyUpdated as EventListener)
  eventSource.addEventListener('telemetry-updated', handleTelemetryUpdated as EventListener)
  eventSource.onopen = () => {
    handlers.onConnectionChange?.(true)
  }
  eventSource.onerror = () => {
    handlers.onConnectionChange?.(false)
  }

  return () => {
    eventSource.removeEventListener('connected', handleConnected)
    eventSource.removeEventListener('incident-created', handleIncidentCreated as EventListener)
    eventSource.removeEventListener('incident-updated', handleIncidentUpdated as EventListener)
    eventSource.removeEventListener('alarm-added', handleAlarmAdded as EventListener)
    eventSource.removeEventListener('topology-updated', handleTopologyUpdated as EventListener)
    eventSource.removeEventListener('telemetry-updated', handleTelemetryUpdated as EventListener)
    eventSource.close()
    handlers.onConnectionChange?.(false)
  }
}

/**
 * Update incident lifecycle status.
 */
export async function updateIncidentStatus(
  id: string,
  status: IncidentStatus,
  resolutionNote?: string
): Promise<IncidentDetails> {
  const response = await apiClient.patch<IncidentDetails>(`/incidents/${id}/status`, {
    status,
    resolutionNote,
  })
  return response.data
}
