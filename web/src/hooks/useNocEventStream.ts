import { useCallback, useEffect, useState } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { subscribeIncidentStream, type IncidentSummary } from '@/api/incidents'

const MAX_VISIBLE_ALERTS = 3

export interface UseNocEventStreamOptions {
  enabled: boolean
}

export function useNocEventStream({ enabled }: UseNocEventStreamOptions) {
  const queryClient = useQueryClient()
  const [alerts, setAlerts] = useState<IncidentSummary[]>([])
  const [isConnected, setIsConnected] = useState(false)

  const dismissAlert = useCallback((incidentId: string) => {
    setAlerts((prev) => prev.filter((item) => item.id !== incidentId))
  }, [])

  const clearAlerts = useCallback(() => {
    setAlerts([])
  }, [])

  useEffect(() => {
    if (!enabled) {
      return
    }

    return subscribeIncidentStream({
      onConnectionChange: (connected) => {
        setIsConnected(connected)
      },
      onIncidentCreated: ({ incident }) => {
        queryClient.invalidateQueries({ queryKey: ['overview'] })
        queryClient.invalidateQueries({ queryKey: ['incidents'] })
        queryClient.invalidateQueries({ queryKey: ['incidents', 'badge'] })
        queryClient.invalidateQueries({ queryKey: ['incident', 'detail', incident.id] })
        queryClient.invalidateQueries({ queryKey: ['topology', 'graph'] })

        if (incident.status !== 'RESOLVED' && incident.status !== 'MITIGATED') {
          setAlerts((prev) => {
            const withoutDup = prev.filter((item) => item.id !== incident.id)
            return [incident, ...withoutDup].slice(0, MAX_VISIBLE_ALERTS)
          })
        }
      },
      onIncidentUpdated: ({ incident }) => {
        queryClient.invalidateQueries({ queryKey: ['overview'] })
        queryClient.invalidateQueries({ queryKey: ['incidents'] })
        queryClient.invalidateQueries({ queryKey: ['incidents', 'badge'] })
        queryClient.invalidateQueries({ queryKey: ['incident', 'detail', incident.id] })
        queryClient.invalidateQueries({ queryKey: ['topology', 'graph'] })
        queryClient.invalidateQueries({ queryKey: ['topology', 'blast-radius'] })

        if (incident.status === 'RESOLVED' || incident.status === 'MITIGATED') {
          setAlerts((prev) => prev.filter((item) => item.id !== incident.id))
        } else {
          setAlerts((prev) =>
            prev.map((item) => (item.id === incident.id ? incident : item))
          )
        }
      },
      onAlarmAdded: ({ incidentId }) => {
        queryClient.invalidateQueries({ queryKey: ['overview'] })
        queryClient.invalidateQueries({ queryKey: ['incidents'] })
        queryClient.invalidateQueries({ queryKey: ['incident', 'detail', incidentId] })
        queryClient.invalidateQueries({ queryKey: ['topology', 'graph'] })
      },
      onTopologyUpdated: () => {
        queryClient.invalidateQueries({ queryKey: ['topology', 'graph'] })
        queryClient.invalidateQueries({ queryKey: ['topology', 'blast-radius'] })
        queryClient.invalidateQueries({ queryKey: ['deviceDirectory'] })
        queryClient.invalidateQueries({ queryKey: ['topologyLinks'] })
        queryClient.invalidateQueries({ queryKey: ['device'] })
        queryClient.invalidateQueries({ queryKey: ['overview'] })
      },
      onTelemetryUpdated: ({ deviceId }) => {
        queryClient.invalidateQueries({ queryKey: ['telemetry', 'snapshot', deviceId] })
        queryClient.invalidateQueries({ queryKey: ['telemetry', 'series', deviceId] })
      },
    })
  }, [enabled, queryClient])

  return {
    alerts: enabled ? alerts : [],
    isConnected: enabled && isConnected,
    dismissAlert,
    clearAlerts,
  }
}
