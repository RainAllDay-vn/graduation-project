import React, { useEffect, useMemo, useRef, useState } from 'react'
import { useNavigate, useSearchParams } from 'react-router-dom'
import { keepPreviousData, useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query'
import type { BlastRadiusReport, DeviceSummary, LinkSummary } from '@/api/topology'
import { getBlastRadius, getTopology, getTopologyNodes } from '@/api/topology'
import {
  getIncidentById,
  updateIncidentStatus,
  type AlarmSummary,
  type IncidentDetails,
  type IncidentStatus,
} from '@/api/incidents'
import {
  getHypotheses,
  getHypothesisById,
  updateHypothesisStatus,
  type HypothesisDetails,
  type HypothesisSummary,
  type UpdateHypothesisStatusPayload,
} from '@/api/hypotheses'
import { runInvestigation, type InvestigationResult } from '@/api/ai'
import { useTheme } from '@/context'
import {
  FaultDocDrawer,
  TopologyCanvas,
  type TopologyCanvasHandle,
  TopologyHeader,
  TopologyLeftSidebar,
  TopologyRightSidebar,
} from './components'
import { type DisplaySettings, DEFAULT_DISPLAY_SETTINGS } from './components/sidebar'
import type { NodeInspectorTab } from './components/inspector'
import type { KHopDistance } from './components/canvas/egoNetwork'

export interface TopologyPageProps {
  /** Optional override for active incident ID */
  initialIncidentId?: string | null
  /** Optional override for focused router ID */
  initialFocusNodeId?: string | null
  /** Optional mocked dataset for Storybook or standalone testing */
  mockData?: {
    nodes: DeviceSummary[]
    links: LinkSummary[]
  }
  /** Optional mocked incident details strictly for Storybook/tests */
  mockIncident?: IncidentDetails | null
  /** Optional mocked blast radius report strictly for Storybook/tests */
  mockBlastRadius?: BlastRadiusReport | null
  /** Optional mocked hypotheses strictly for Storybook/tests */
  mockHypotheses?: HypothesisSummary[]
}

export const TopologyPage: React.FC<TopologyPageProps> = ({
  initialIncidentId,
  initialFocusNodeId,
  mockData,
  mockIncident,
  mockBlastRadius,
  mockHypotheses,
}) => {
  const [searchParams] = useSearchParams()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const { locale } = useTheme()

  // 1. Resolve URL search parameters vs props
  const incidentId = initialIncidentId !== undefined
    ? initialIncidentId
    : searchParams.get('incidentId')

  const focusNodeId = initialFocusNodeId !== undefined
    ? initialFocusNodeId
    : searchParams.get('focusNodeId')

  // Interactive filter & navigation state driving backend topology refetching
  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null)
  const [selectedLinkId, setSelectedLinkId] = useState<string | null>(null)
  const [rightInspectorTab, setRightInspectorTab] = useState<NodeInspectorTab>('identity')
  const [selectedAlarmId, setSelectedAlarmId] = useState<string | null>(null)
  const [selectedFaultCode, setSelectedFaultCode] = useState<string | null>(null)
  const [selectedSite, setSelectedSite] = useState<string | null>(null)
  const [kHopAnchorNodeId, setKHopAnchorNodeId] = useState<string | null>(null)
  const canvasRef = useRef<TopologyCanvasHandle>(null)
  const autoPannedIncidentRef = useRef<string | null>(null)
  const lastPannedHypothesisRef = useRef<string | null>(null)

  const [focusedNodeIds, setFocusedNodeIds] = useState<Set<string>>(() => {
    const s = new Set<string>()
    if (focusNodeId) s.add(focusNodeId)
    return s
  })
  const [dismissedEpicenterKey, setDismissedEpicenterKey] = useState<string | null>(null)

  const [currentKHop, setCurrentKHop] = useState<KHopDistance>(() => {
    const p = searchParams.get('kHop')
    const parsed = p ? parseInt(p, 10) : NaN
    if (Number.isInteger(parsed) && parsed >= 1) {
      return Math.min(parsed, 3) as KHopDistance
    }
    return 1
  })

  // 2. Fetch active incident details & blast radius in Incident Mode (Step 3.1 / §5.6)
  const incidentQuery = useQuery({
    queryKey: ['incident', 'detail', incidentId],
    queryFn: () => getIncidentById(incidentId as string),
    enabled: Boolean(incidentId && !mockData && !mockIncident),
    staleTime: 30000,
  })

  const incidentData = mockIncident ?? incidentQuery.data ?? null

  const blastRadiusQuery = useQuery({
    queryKey: ['topology', 'blast-radius', incidentData?.primaryDeviceId],
    queryFn: () => getBlastRadius(incidentData!.primaryDeviceId),
    enabled: Boolean(incidentId && incidentData?.primaryDeviceId && !mockData && !mockBlastRadius),
    staleTime: 30000,
  })

  const blastRadiusReport = mockBlastRadius ?? blastRadiusQuery.data ?? null

  // 2c. Fetch AI hypotheses & details for active incident (Step 3.3 / §4.3)
  const hypothesesQuery = useQuery({
    queryKey: ['hypotheses', incidentId],
    queryFn: () => getHypotheses(incidentId as string),
    enabled: Boolean(incidentId && !mockData && !mockHypotheses),
    staleTime: 30000,
  })

  const hypotheses = useMemo(
    () => mockHypotheses ?? hypothesesQuery.data ?? [],
    [mockHypotheses, hypothesesQuery.data]
  )

  const [expandedHypothesisId, setExpandedHypothesisId] = useState<number | null>(null)

  const hypothesisDetailQuery = useQuery({
    queryKey: ['hypothesis', 'detail', incidentId, expandedHypothesisId],
    queryFn: () => getHypothesisById(incidentId as string, expandedHypothesisId as number),
    enabled: Boolean(incidentId && expandedHypothesisId != null && !mockData && !mockHypotheses),
    staleTime: 30000,
  })

  const rejectedHypothesisIds = useMemo(
    () => hypotheses.filter((h) => h.status === 'REJECTED').map((h) => h.id),
    [hypotheses]
  )

  const rejectedDetailQueries = useQueries({
    queries: rejectedHypothesisIds.map((id) => ({
      queryKey: ['hypothesis', 'detail', incidentId, id],
      queryFn: () => getHypothesisById(incidentId as string, id),
      enabled: Boolean(incidentId && !mockData && !mockHypotheses),
      staleTime: 30000,
    })),
  })

  const hypothesisDetailsById = useMemo(() => {
    const map: Record<number, HypothesisDetails> = {}
    if (hypothesisDetailQuery.data) {
      map[hypothesisDetailQuery.data.id] = hypothesisDetailQuery.data
    }
    rejectedDetailQueries.forEach((q) => {
      if (q.data) {
        map[q.data.id] = q.data
      }
    })
    return map
  }, [hypothesisDetailQuery.data, rejectedDetailQueries])

  const updateHypothesisMutation = useMutation({
    mutationFn: ({
      hypothesisId,
      payload,
    }: {
      hypothesisId: number
      payload: UpdateHypothesisStatusPayload
    }) => updateHypothesisStatus(incidentId as string, hypothesisId, payload),
    onSuccess: async (updatedDetails, variables) => {
      if (!incidentId) return
      queryClient.setQueryData(
        ['hypothesis', 'detail', incidentId, variables.hypothesisId],
        updatedDetails
      )
      queryClient.setQueryData<HypothesisSummary[]>(
        ['hypotheses', incidentId],
        (prev) =>
          prev?.map((item) =>
            item.id === variables.hypothesisId
              ? { ...item, status: updatedDetails.status }
              : item
          ) ?? []
      )
      queryClient.invalidateQueries({ queryKey: ['hypotheses', incidentId] })

      if (
        variables.payload.status === 'CONFIRMED' &&
        incidentData &&
        (incidentData.status === 'OPEN' || incidentData.status === 'PRIORITIZED')
      ) {
        await updateIncidentStatus(incidentId, 'INVESTIGATING')
        queryClient.invalidateQueries({ queryKey: ['incident', 'detail', incidentId] })
        queryClient.invalidateQueries({ queryKey: ['overview'] })
        queryClient.invalidateQueries({ queryKey: ['incidents', 'badge'] })
      }
    },
  })

  const [investigationResultByIncident, setInvestigationResultByIncident] = useState<
    Record<string, InvestigationResult>
  >({})
  const [investigationErrorByIncident, setInvestigationErrorByIncident] = useState<
    Record<string, string | null>
  >({})

  const runInvestigationMutation = useMutation({
    mutationFn: (targetIncidentId: string) => runInvestigation(targetIncidentId),
    onMutate: (targetIncidentId) => {
      setInvestigationErrorByIncident((prev) => ({
        ...prev,
        [targetIncidentId]: null,
      }))
    },
    onSuccess: (result, targetIncidentId) => {
      setInvestigationResultByIncident((prev) => ({
        ...prev,
        [targetIncidentId]: result,
      }))

      result.hypotheses.forEach((details) => {
        queryClient.setQueryData(
          ['hypothesis', 'detail', targetIncidentId, details.id],
          details
        )
      })

      queryClient.setQueryData<HypothesisSummary[]>(
        ['hypotheses', targetIncidentId],
        (prev) => {
          const existing = prev ?? []
          const byId = new Map<number, HypothesisSummary>()
          existing.forEach((item) => byId.set(item.id, item))
          result.hypotheses.forEach((item) => byId.set(item.id, item))
          return Array.from(byId.values()).sort((a, b) => a.rank - b.rank)
        }
      )
      queryClient.invalidateQueries({ queryKey: ['hypotheses', targetIncidentId] })

      if (result.hypotheses.length > 0) {
        lastPannedHypothesisRef.current = null
        setExpandedHypothesisId(result.hypotheses[0].id)
      }
    },
    onError: (err, targetIncidentId) => {
      const apiErr = err as { response?: { status?: number; data?: { message?: string } }; message?: string }
      const message =
        apiErr?.response?.data?.message ||
        (apiErr?.response?.status === 409
          ? locale === 'en'
            ? 'Incident is already resolved.'
            : 'Sự cố đã được giải quyết, không thể chẩn đoán thêm.'
          : apiErr?.message) ||
        (locale === 'en'
          ? 'Failed to run AI investigation.'
          : 'Không thể chạy chẩn đoán AI. Vui lòng thử lại.')
      setInvestigationErrorByIncident((prev) => ({
        ...prev,
        [targetIncidentId]: message,
      }))
    },
  })

  const updateIncidentStatusMutation = useMutation({
    mutationFn: ({
      status,
      resolutionNote,
    }: {
      status: IncidentStatus
      resolutionNote?: string
    }) => updateIncidentStatus(incidentId as string, status, resolutionNote),
    onSuccess: (updatedIncident) => {
      if (!incidentId) return
      queryClient.setQueryData(['incident', 'detail', incidentId], updatedIncident)
      queryClient.invalidateQueries({ queryKey: ['incident', 'detail', incidentId] })
      queryClient.invalidateQueries({ queryKey: ['overview'] })
      queryClient.invalidateQueries({ queryKey: ['incidents', 'badge'] })
    },
  })

  const incidentPrimaryDeviceId = incidentData?.primaryDeviceId
  const currentEpicenterKey =
    incidentId && incidentPrimaryDeviceId
      ? `${incidentId}:${incidentPrimaryDeviceId}`
      : null

  const expandedHypothesisDetails =
    expandedHypothesisId != null ? hypothesisDetailsById[expandedHypothesisId] ?? null : null

  const hypothesisFocusNodeIds = useMemo(() => {
    if (!incidentId || !expandedHypothesisDetails) return []
    const candidates = [
      expandedHypothesisDetails.sourceNode,
      expandedHypothesisDetails.targetNode,
      expandedHypothesisDetails.targetType === 'NODE'
        ? expandedHypothesisDetails.targetId
        : null,
    ].filter((id): id is string => Boolean(id))

    return Array.from(new Set(candidates))
  }, [incidentId, expandedHypothesisDetails])

  const effectiveFocusedNodeIds = useMemo(() => {
    const next = new Set(focusedNodeIds)
    if (hypothesisFocusNodeIds.length > 0) {
      hypothesisFocusNodeIds.forEach((id) => next.add(id))
    } else if (
      incidentId &&
      incidentPrimaryDeviceId &&
      dismissedEpicenterKey !== currentEpicenterKey
    ) {
      next.add(incidentPrimaryDeviceId)
    }
    return next
  }, [
    focusedNodeIds,
    hypothesisFocusNodeIds,
    incidentId,
    incidentPrimaryDeviceId,
    dismissedEpicenterKey,
    currentEpicenterKey,
  ])

  const activeFocusIds = useMemo(
    () => Array.from(effectiveFocusedNodeIds).sort(),
    [effectiveFocusedNodeIds]
  )

  const needsDefaultTarget =
    !mockData &&
    !incidentId &&
    activeFocusIds.length === 0 &&
    !kHopAnchorNodeId &&
    !selectedSite

  const defaultTargetQuery = useQuery({
    queryKey: ['topology', 'default-target'],
    queryFn: async (): Promise<{ site?: string; focusNodeId?: string } | null> => {
      const countPage = await getTopologyNodes({ page: 0, size: 1 })
      if (countPage.totalElements === 0) {
        return null
      }
      const randomIdx = Math.floor(Math.random() * countPage.totalElements)
      const pickedPage =
        randomIdx === 0 ? countPage : await getTopologyNodes({ page: randomIdx, size: 1 })
      const picked = pickedPage.content[0]
      if (!picked) {
        return null
      }
      const trimmedSite = picked.site?.trim()
      return trimmedSite ? { site: trimmedSite } : { focusNodeId: picked.id }
    },
    enabled: needsDefaultTarget,
    staleTime: Infinity,
  })

  const effectiveSite =
    selectedSite ??
    (needsDefaultTarget ? defaultTargetQuery.data?.site ?? null : null)

  const defaultFocusNodeId = defaultTargetQuery.data?.focusNodeId

  const effectiveRequestFocusIds = useMemo(() => {
    if (activeFocusIds.length > 0) return activeFocusIds
    if (kHopAnchorNodeId) return [kHopAnchorNodeId]
    if (needsDefaultTarget && defaultFocusNodeId) {
      return [defaultFocusNodeId]
    }
    return undefined
  }, [activeFocusIds, kHopAnchorNodeId, needsDefaultTarget, defaultFocusNodeId])

  const hasTopologyTarget = Boolean(
    effectiveRequestFocusIds?.length || incidentId || effectiveSite
  )

  // 2d. Fetch bounded topology subgraph from backend whenever focus node(s), k-Hop, or site change
  const {
    data: remoteData,
    isLoading: isTopologyQueryLoading,
    isFetching: isTopologyQueryFetching,
    isError: isTopologyQueryError,
    error: topologyQueryError,
    refetch,
  } = useQuery({
    queryKey: [
      'topology',
      'graph',
      incidentId ?? null,
      effectiveRequestFocusIds ?? [],
      currentKHop,
      effectiveSite ?? null,
    ],
    queryFn: () =>
      getTopology({
        focusNodeIds: effectiveRequestFocusIds,
        incidentId: incidentId || undefined,
        kHop: currentKHop,
        site: effectiveSite || undefined,
      }),
    enabled: !mockData && hasTopologyTarget,
    placeholderData: keepPreviousData,
    staleTime: 30000,
  })

  const isLoading = isTopologyQueryLoading || (needsDefaultTarget && defaultTargetQuery.isLoading)
  const isFetching = isTopologyQueryFetching || (needsDefaultTarget && defaultTargetQuery.isFetching)
  const isError = isTopologyQueryError || (needsDefaultTarget && defaultTargetQuery.isError)
  const error = topologyQueryError ?? defaultTargetQuery.error

  // Use provided mockData strictly for Storybook/tests; otherwise use remoteData from API
  const nodes = useMemo(() => {
    if (mockData) return mockData.nodes
    return remoteData?.nodes ?? []
  }, [mockData, remoteData])

  const links = useMemo(() => {
    if (mockData) return mockData.links
    return remoteData?.links ?? []
  }, [mockData, remoteData])

  const availableSites = useMemo(() => {
    if (mockData) {
      const set = new Set<string>()
      mockData.nodes.forEach((n) => {
        if (n.site) set.add(n.site)
      })
      return Array.from(set).sort((a, b) => a.localeCompare(b))
    }
    return remoteData?.availableSites
  }, [mockData, remoteData?.availableSites])

  const visibleHypothesisFocusNodeIds = useMemo(
    () => hypothesisFocusNodeIds.filter((id) => nodes.some((n) => n.id === id)),
    [hypothesisFocusNodeIds, nodes]
  )

  useEffect(() => {
    if (expandedHypothesisId == null || visibleHypothesisFocusNodeIds.length === 0) return
    const panKey = `${expandedHypothesisId}:${visibleHypothesisFocusNodeIds.join(',')}`
    if (lastPannedHypothesisRef.current === panKey) return
    lastPannedHypothesisRef.current = panKey
    canvasRef.current?.panToNode(visibleHypothesisFocusNodeIds[0])
  }, [expandedHypothesisId, visibleHypothesisFocusNodeIds])

  // Auto-pan canvas once to incident epicenter when incident details & graph load (Step 3.1)
  useEffect(() => {
    const epicenterId = incidentData?.primaryDeviceId
    if (!incidentId || !epicenterId || nodes.length === 0) return
    const panKey = `${incidentId}:${epicenterId}`
    if (autoPannedIncidentRef.current === panKey) return
    if (!nodes.some((n) => n.id === epicenterId)) return

    const timer = window.setTimeout(() => {
      canvasRef.current?.panToNode(epicenterId)
      autoPannedIncidentRef.current = panKey
    }, 80)

    return () => window.clearTimeout(timer)
  }, [incidentId, incidentData?.primaryDeviceId, nodes])

  // Visual display toggles (Tab Hiển thị: Tier bands, centerlines, counts, port labels)
  const [displaySettings, setDisplaySettings] = useState<DisplaySettings>(DEFAULT_DISPLAY_SETTINGS)

  const handleDisplaySettingChange = <K extends keyof DisplaySettings>(
    key: K,
    value: DisplaySettings[K]
  ) => {
    setDisplaySettings((prev) => ({ ...prev, [key]: value }))
  }

  const handleKHopChange = (newKHop: KHopDistance) => {
    if (
      activeFocusIds.length === 0 &&
      !selectedSite &&
      !incidentId &&
      !kHopAnchorNodeId
    ) {
      const anchor = selectedNodeId || nodes[0]?.id || null
      if (anchor) {
        setKHopAnchorNodeId(anchor)
      }
    }
    setCurrentKHop(newKHop)
  }

  const handleSiteClick = (site: string) => {
    setKHopAnchorNodeId(null)
    const hasExplicitTarget = Boolean(incidentId || activeFocusIds.length > 0)
    setSelectedSite((prev) => {
      if (prev === site) {
        return hasExplicitTarget ? null : prev
      }
      if (!prev && effectiveSite === site && !hasExplicitTarget) {
        return prev
      }
      return site
    })
  }

  const handleResetDisplaySettings = () => {
    setDisplaySettings(DEFAULT_DISPLAY_SETTINGS)
    setCurrentKHop(1)
    setSelectedSite(null)
    setKHopAnchorNodeId(null)
  }

  const selectedNode = useMemo(
    () => (selectedNodeId ? nodes.find((n) => n.id === selectedNodeId) ?? null : null),
    [selectedNodeId, nodes]
  )

  const selectedLink = useMemo(
    () => (selectedLinkId ? links.find((l) => l.linkId === selectedLinkId) ?? null : null),
    [selectedLinkId, links]
  )

  // Incident blast radius affected links from BlastRadiusReport API (Step 3.1 / §5.6)
  const blastRadiusLinkIds = useMemo(() => {
    if (!incidentId || !blastRadiusReport?.affectedLinkIds?.length) return undefined
    return blastRadiusReport.affectedLinkIds
  }, [incidentId, blastRadiusReport])

  const incidentAlarms = useMemo(
    () => incidentData?.alarms ?? [],
    [incidentData]
  )

  const confirmedHypothesis = useMemo(
    () => hypotheses.find((h) => h.status === 'CONFIRMED') ?? null,
    [hypotheses]
  )

  // Toggle hypothesis accordion without altering Right Inspector selection (§4.3)
  const handleToggleHypothesis = (hypothesis: HypothesisSummary) => {
    setExpandedHypothesisId((prev) => {
      const next = prev === hypothesis.id ? null : hypothesis.id
      if (next === null) {
        lastPannedHypothesisRef.current = null
      }
      return next
    })
  }

  const handleUpdateHypothesisStatus = async (
    hypothesisId: number,
    payload: UpdateHypothesisStatusPayload
  ) => {
    if (!incidentId) return
    await updateHypothesisMutation.mutateAsync({ hypothesisId, payload })
  }

  const handleRunInvestigation = async () => {
    if (!incidentId) return
    await runInvestigationMutation.mutateAsync(incidentId)
  }

  // Single click: Only updates selection and inspector context (Stylebook §3.5: "không đụng beacon")
  const handleSelectNode = (node: DeviceSummary) => {
    setSelectedNodeId((prev) => (prev === node.id ? null : node.id))
    setSelectedLinkId(null)
    setSelectedAlarmId(null)
  }

  // Device selection from Left Sidebar directory: updates selection in inspector and pans canvas to center node
  const handleSelectDeviceFromSidebar = (device: DeviceSummary) => {
    setSelectedNodeId(device.id)
    setSelectedLinkId(null)
    setSelectedAlarmId(null)
    canvasRef.current?.panToNode(device.id)
  }

  // Timeline alarm row click (§4.2): center & focus alarm.deviceId + auto-open Alerts detail panel
  const handleSelectAlarmFromTimeline = (alarm: AlarmSummary) => {
    setSelectedAlarmId(alarm.id)
    setSelectedNodeId(alarm.deviceId)
    setSelectedLinkId(null)
    setRightInspectorTab('alerts')

    if (
      incidentId &&
      incidentPrimaryDeviceId === alarm.deviceId &&
      currentEpicenterKey
    ) {
      setDismissedEpicenterKey(null)
    }

    setFocusedNodeIds((prev) => {
      const next = new Set(prev)
      next.add(alarm.deviceId)
      return next
    })

    canvasRef.current?.panToNode(alarm.deviceId)
  }

  // Fault code badge click (§4.2 -> FaultDocDrawer)
  const handleSelectFaultCode = (faultCode: string, alarm: AlarmSummary) => {
    setSelectedFaultCode(faultCode)
    handleSelectAlarmFromTimeline(alarm)
  }

  // Right Inspector Alerts tab fault code lookup (opens FaultDocDrawer without changing inspector selection)
  const handleOpenFaultDoc = (faultCode: string) => {
    setSelectedFaultCode(faultCode)
  }

  const handleUpdateIncidentLifecycleStatus = async (
    status: IncidentStatus,
    resolutionNote?: string
  ) => {
    if (!incidentId) return
    await updateIncidentStatusMutation.mutateAsync({ status, resolutionNote })
  }

  // Double click: Toggles beacon focus on / off (Stylebook §3.5: "Bấm đúp một node → beacon... Bấm đúp lại → biến mất")
  const handleFocusNode = (node: DeviceSummary) => {
    setKHopAnchorNodeId(null)
    if (
      incidentId &&
      incidentData?.primaryDeviceId === node.id &&
      currentEpicenterKey
    ) {
      if (effectiveFocusedNodeIds.has(node.id)) {
        setDismissedEpicenterKey(currentEpicenterKey)
        setFocusedNodeIds((prev) => {
          const next = new Set(prev)
          next.delete(node.id)
          return next
        })
      } else {
        setDismissedEpicenterKey(null)
      }
      return
    }

    setFocusedNodeIds((prev) => {
      const next = new Set(prev)
      if (next.has(node.id)) {
        next.delete(node.id)
      } else {
        next.add(node.id)
      }
      return next
    })
  }

  const handleClearFocus = () => {
    setKHopAnchorNodeId(null)
    setFocusedNodeIds(new Set())
    if (currentEpicenterKey) {
      setDismissedEpicenterKey(currentEpicenterKey)
    }
  }

  const handleSelectLink = (link: LinkSummary) => {
    setSelectedLinkId((prev) => (prev === link.linkId ? null : link.linkId))
    setSelectedNodeId(null)
  }

  const handleCloseInspect = () => {
    setSelectedNodeId(null)
    setSelectedLinkId(null)
    setSelectedAlarmId(null)
    setRightInspectorTab('identity')
  }

  return (
    <div
      className="w-full h-full flex flex-col bg-[#f8fafc] dark:bg-[#070a10] text-[#0f172a] dark:text-[#f8fafc] overflow-hidden select-none"
      data-testid="topology-page"
      data-active-fault-code={selectedFaultCode || undefined}
    >
      {/* 1. Contextual Thin Top Header (Stylebook §0.1) */}
      <TopologyHeader
        incidentId={incidentId}
        incidentTitle={incidentData?.title}
        incidentStatus={incidentData?.status}
        confirmedHypothesisLabel={
          confirmedHypothesis ? confirmedHypothesis.shortTitle || confirmedHypothesis.title : null
        }
        onExitIncident={incidentId ? () => navigate('/topology') : undefined}
        totalNodes={nodes.length}
        totalLinks={links.length}
        focusNodeId={
          effectiveFocusedNodeIds.size === 1
            ? Array.from(effectiveFocusedNodeIds)[0]
            : effectiveFocusedNodeIds.size > 1
              ? `${effectiveFocusedNodeIds.size} TIÊU ĐIỂM`
              : null
        }
        focusHop={currentKHop}
        locale={locale}
      />

      {/* 2. 3-Column Workspace Body */}
      <div className="flex-1 flex min-h-0 overflow-hidden relative">
        {/* Left Sidebar: Navigation & Directory */}
        <TopologyLeftSidebar
          incidentId={incidentId}
          incidentStatus={incidentData?.status ?? null}
          alarms={incidentAlarms}
          isLoadingAlarms={Boolean(incidentId && !mockData && !mockIncident && incidentQuery.isLoading)}
          selectedAlarmId={selectedAlarmId}
          onSelectAlarm={handleSelectAlarmFromTimeline}
          onSelectFaultCode={handleSelectFaultCode}
          hypotheses={hypotheses}
          expandedHypothesisId={expandedHypothesisId}
          expandedHypothesisDetails={expandedHypothesisDetails}
          hypothesisDetailsById={hypothesisDetailsById}
          isLoadingHypotheses={Boolean(incidentId && !mockData && !mockHypotheses && hypothesesQuery.isLoading)}
          isLoadingHypothesisDetails={Boolean(expandedHypothesisId != null && hypothesisDetailQuery.isLoading)}
          isUpdatingHypothesisStatus={updateHypothesisMutation.isPending}
          isRunningInvestigation={
            runInvestigationMutation.isPending && runInvestigationMutation.variables === incidentId
          }
          investigationError={
            incidentId ? investigationErrorByIncident[incidentId] ?? null : null
          }
          lastInvestigationResult={
            incidentId ? investigationResultByIncident[incidentId] ?? null : null
          }
          onRunInvestigation={
            incidentId && !mockData && !mockHypotheses ? handleRunInvestigation : undefined
          }
          onToggleHypothesis={handleToggleHypothesis}
          onUpdateHypothesisStatus={handleUpdateHypothesisStatus}
          nodes={nodes}
          selectedNodeId={selectedNodeId}
          onSelectDevice={handleSelectDeviceFromSidebar}
          displaySettings={displaySettings}
          onDisplaySettingChange={handleDisplaySettingChange}
          kHop={currentKHop}
          onKHopChange={handleKHopChange}
          onResetDisplaySettings={handleResetDisplaySettings}
          locale={locale}
        />

        {/* Center: Stratified 5-Tier Canvas Engine */}
        <main className="flex-1 h-full min-w-0 min-h-0 relative overflow-hidden bg-[#f8fafc] dark:bg-[#070a10]">
          {isFetching && !isLoading && !mockData && (
            <div
              className="pointer-events-none absolute top-3.5 left-1/2 -translate-x-1/2 z-30 flex items-center gap-2 px-3 py-1 rounded-full border border-sky-500/30 bg-white/90 dark:bg-[#0f172a]/90 backdrop-blur-sm shadow-sm"
              data-testid="topology-refetching-pill"
            >
              <div className="w-3 h-3 border-2 border-sky-500 border-t-transparent rounded-full animate-spin" />
              <span className="font-mono text-[10px] font-bold tracking-wider text-sky-700 dark:text-sky-300 uppercase">
                {locale === 'en' ? 'UPDATING TOPOLOGY…' : 'ĐANG CẬP NHẬT TOPOLOGY…'}
              </span>
            </div>
          )}
          {isLoading && !mockData ? (
            <div className="w-full h-full flex flex-col items-center justify-center text-slate-400">
              <div className="w-8 h-8 border-2 border-sky-500 border-t-transparent rounded-full animate-spin" />
              <span className="font-mono text-xs font-bold tracking-wider mt-2.5">
                {locale === 'en' ? 'LOADING TOPOLOGY GRAPH…' : 'ĐANG TẢI BẢN ĐỒ TOPOLOGY…'}
              </span>
            </div>
          ) : isError && !mockData ? (
            <div className="w-full h-full flex flex-col items-center justify-center text-rose-500 px-4 text-center">
              <svg className="w-10 h-10 mb-3 text-rose-500/80" fill="none" viewBox="0 0 24 24" stroke="currentColor">
                <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={1.5} d="M12 9v2m0 4h.01m-6.938 4h13.856c1.54 0 2.502-1.667 1.732-3L13.732 4c-.77-1.333-2.694-1.333-3.464 0L3.34 16c-.77 1.333.192 3 1.732 3z" />
              </svg>
              <h3 className="font-semibold text-sm text-slate-800 dark:text-slate-100">
                {locale === 'en' ? 'Failed to Load Topology Graph' : 'Không thể tải bản đồ topology'}
              </h3>
              <p className="font-mono text-xs text-slate-500 dark:text-slate-400 mt-1 max-w-md">
                {(error as { response?: { data?: { message?: string } } })?.response?.data?.message || (error as Error)?.message || (locale === 'en' ? 'Unable to connect to topology service' : 'Không thể kết nối đến máy chủ topology')}
              </p>
              <button
                type="button"
                onClick={() => refetch()}
                className="mt-3.5 px-3 py-1 text-xs font-mono font-semibold rounded bg-rose-500/10 hover:bg-rose-500/20 text-rose-600 dark:text-rose-400 border border-rose-500/30 transition-colors cursor-pointer"
              >
                {locale === 'en' ? 'RETRY' : 'THỬ LẠI'}
              </button>
            </div>
          ) : !mockData && nodes.length === 0 ? (
            <div className="w-full h-full flex flex-col items-center justify-center text-slate-400 px-4 text-center">
              <span className="font-mono text-sm font-semibold text-slate-600 dark:text-slate-300">
                {locale === 'en' ? 'No Topology Data Found' : 'Không tìm thấy dữ liệu mạng'}
              </span>
              <p className="font-mono text-xs text-slate-400 mt-1">
                {locale === 'en' ? '0 devices and 0 links returned from topology service.' : '0 thiết bị và 0 liên kết trả về từ máy chủ.'}
              </p>
            </div>
          ) : (
            <TopologyCanvas
              ref={canvasRef}
              nodes={nodes}
              links={links}
              locale={locale}
              selectedNodeId={selectedNodeId || undefined}
              selectedLinkId={selectedLinkId || undefined}
              focusedNodeIds={Array.from(effectiveFocusedNodeIds)}
              selectedSite={effectiveSite}
              availableSites={availableSites}
              onSiteClick={handleSiteClick}
              blastRadiusLinkIds={blastRadiusLinkIds}
              blastRadiusReport={blastRadiusReport}
              isIncidentMode={Boolean(incidentId)}
              kHop={currentKHop}
              filterMode="prune"
              onKHopChange={handleKHopChange}
              onSelectNode={handleSelectNode}
              onFocusNode={handleFocusNode}
              onClearFocus={handleClearFocus}
              onSelectLink={handleSelectLink}
              showTierBands={displaySettings.showTierBands}
              showCenterlines={displaySettings.showCenterlines}
              showCounts={displaySettings.showCounts}
              showPortLabels={displaySettings.showPortLabels}
              showLegend={true}
              showControls={true}
              showKHopControls={true}
            />
          )}

          {/* Sliding Fault Knowledge Drawer anchored to left edge of canvas (§Step 3.4b) */}
          <FaultDocDrawer
            key={selectedFaultCode ?? 'closed'}
            faultCode={selectedFaultCode}
            onClose={() => setSelectedFaultCode(null)}
            locale={locale}
          />
        </main>

        {/* Right Sidebar: Network Health Overview & Inspector */}
        <TopologyRightSidebar
          nodes={nodes}
          links={links}
          selectedNode={selectedNode}
          selectedLink={selectedLink}
          incidentId={incidentId}
          incidentStatus={incidentData?.status ?? null}
          incidentAlarms={incidentAlarms}
          activeNodeTab={rightInspectorTab}
          onNodeTabChange={setRightInspectorTab}
          selectedAlarmId={selectedAlarmId}
          onSelectAlarmId={setSelectedAlarmId}
          isLoadingAlarms={Boolean(incidentId && !mockData && !mockIncident && incidentQuery.isLoading)}
          isUpdatingIncidentStatus={updateIncidentStatusMutation.isPending}
          onUpdateIncidentStatus={
            incidentId && !mockData ? handleUpdateIncidentLifecycleStatus : undefined
          }
          onSelectFaultCode={handleOpenFaultDoc}
          onSelectNode={handleSelectDeviceFromSidebar}
          onSelectLink={handleSelectLink}
          onCloseInspect={handleCloseInspect}
          locale={locale}
        />
      </div>
    </div>
  )
}

export default TopologyPage
