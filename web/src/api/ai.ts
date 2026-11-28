import { apiClient } from './client'
import type { HypothesisDetails } from './hypotheses'

/**
 * Aggregated outcome of one AI root-cause investigation run
 * (mirrors com.gr2.noc.ai.dto.InvestigationResult).
 */
export interface InvestigationResult {
  incidentId: string
  hypotheses: HypothesisDetails[]
  consultedRunbooks: string[]
  duration?: string | null
  engineType?: string | null
}

/**
 * Trigger the automated AI investigation workflow for an incident.
 * Persists up to 3 ranked hypotheses and returns the aggregated result.
 */
export async function runInvestigation(incidentId: string): Promise<InvestigationResult> {
  const response = await apiClient.post<InvestigationResult>(
    `/incidents/${encodeURIComponent(incidentId)}/investigation/run`
  )
  return response.data
}

/**
 * Retrieve the latest investigation state reassembled from persisted hypotheses.
 */
export async function getLatestInvestigation(incidentId: string): Promise<InvestigationResult> {
  const response = await apiClient.get<InvestigationResult>(
    `/incidents/${encodeURIComponent(incidentId)}/investigation/latest`
  )
  return response.data
}
