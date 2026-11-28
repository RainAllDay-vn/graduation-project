import type { DeviceLayer, DeviceSummary } from '@/api/topology'
import type {
  CanvasDimensions,
  NodePosition,
  StratifiedLayoutResult,
  TierBound,
  TierDefinition,
  TierLevel,
} from './types'

export const DEFAULT_CANVAS_DIMENSIONS: CanvasDimensions = {
  width: 1200,
  height: 780,
  paddingX: 80,
  paddingY: 24,
}

export const DEFAULT_NODE_WIDTH = 84
export const DEFAULT_NODE_HEIGHT = 40
export const MIN_NODE_GAP = 36

/**
 * Computes a node card width that fits its device ID cleanly without horizontal text overflow.
 */
export function getNodeCardWidth(nodeId: string): number {
  const cleanLength = (nodeId || '').trim().length
  return Math.max(DEFAULT_NODE_WIDTH, Math.ceil(cleanLength * 7.2 + 24))
}

export const TIER_DEFINITIONS: TierDefinition[] = [
  {
    tier: 1,
    nameVi: 'TẦNG 1 · BIÊN QUỐC TẾ & PEERING',
    nameEn: 'TIER 1 · PEERING & NATIONAL BORDER GATEWAY',
    shortName: 'PEERING & BORDER',
    y: 24,
    height: 140,
    layers: ['PEER', 'IGW'],
  },
  {
    tier: 2,
    nameVi: 'TẦNG 2 · XƯƠNG SỐNG LÕI TỈNH / VÙNG',
    nameEn: 'TIER 2 · PROVINCIAL CORE BACKBONE',
    shortName: 'CORE BACKBONE',
    y: 188,
    height: 140,
    layers: ['CORE'],
  },
  {
    tier: 3,
    nameVi: 'TẦNG 3 · TỔNG HỢP BIÊN',
    nameEn: 'TIER 3 · EDGE AGGREGATION',
    shortName: 'EDGE AGGREGATION',
    y: 352,
    height: 140,
    layers: ['AGGREGATION'],
  },
  {
    tier: 4,
    nameVi: 'TẦNG 4 · TRUNG TÂM METRO TỔNG ĐÀI',
    nameEn: 'TIER 4 · METRO EXCHANGE HUBS',
    shortName: 'METRO EXCHANGE',
    y: 516,
    height: 140,
    layers: ['EXCHANGE'],
  },
]

export const TIER_COLORS: Record<TierLevel, string> = {
  1: '#a855f7', // Purple
  2: '#f97316', // Orange
  3: '#06b6d4', // Cyan
  4: '#3b82f6', // Blue
}

/**
 * Maps a network device layer to its corresponding stratified tier level (1 to 4).
 */
export function getTierForLayer(layer: DeviceLayer): TierLevel {
  switch (layer) {
    case 'PEER':
    case 'IGW':
      return 1
    case 'CORE':
      return 2
    case 'AGGREGATION':
      return 3
    case 'EXCHANGE':
    case 'ACCESS':
      return 4
    default:
      return 3
  }
}

/**
 * Retrieves the tier definition for a given tier level.
 */
export function getTierDefinition(tier: TierLevel): TierDefinition {
  const found = TIER_DEFINITIONS.find((def) => def.tier === tier)
  if (!found) {
    return TIER_DEFINITIONS[2] // Fallback to Tier 3
  }
  return found
}

export interface ComputeLayoutOptions {
  width?: number
  height?: number
  paddingX?: number
  paddingY?: number
}

/**
 * Computes deterministic, tier-invariant coordinates for network nodes across 5 stratified bands.
 * Nodes within each tier are grouped by site and ordered by ID to eliminate edge tangling.
 */
export function computeStratifiedLayout(
  nodes: DeviceSummary[] = [],
  options: ComputeLayoutOptions = {}
): StratifiedLayoutResult {
  const minWidth = options.width ?? DEFAULT_CANVAS_DIMENSIONS.width
  const height = options.height ?? DEFAULT_CANVAS_DIMENSIONS.height
  const paddingX = options.paddingX ?? DEFAULT_CANVAS_DIMENSIONS.paddingX
  const paddingY = options.paddingY ?? DEFAULT_CANVAS_DIMENSIONS.paddingY

  const nodePositions = new Map<string, NodePosition>()
  const tierBounds: TierBound[] = []

  // Group nodes by tier
  const tierMap = new Map<TierLevel, DeviceSummary[]>()
  for (const def of TIER_DEFINITIONS) {
    tierMap.set(def.tier, [])
  }

  for (const node of nodes) {
    const tier = getTierForLayer(node.layer)
    const list = tierMap.get(tier)
    if (list) {
      list.push(node)
    }
  }

  // Sort nodes per tier and compute required horizontal width so cards never overlap
  const tierEntries = TIER_DEFINITIONS.map((def) => {
    const tierNodes = tierMap.get(def.tier) ?? []
    tierNodes.sort((a, b) => {
      const siteCompare = (a.site || '').localeCompare(b.site || '')
      if (siteCompare !== 0) return siteCompare
      return (a.id || '').localeCompare(b.id || '')
    })
    const widths = tierNodes.map((n) => getNodeCardWidth(n.id))
    const totalNodeWidth = widths.reduce((sum, w) => sum + w, 0)
    const requiredAvailableWidth =
      tierNodes.length > 0 ? totalNodeWidth + (tierNodes.length + 1) * MIN_NODE_GAP : 0
    return { def, tierNodes, widths, totalNodeWidth, requiredAvailableWidth }
  })

  const maxRequiredAvailableWidth = tierEntries.reduce(
    (max, entry) => Math.max(max, entry.requiredAvailableWidth),
    0
  )

  const dimensions: CanvasDimensions = {
    width: Math.max(minWidth, paddingX * 2 + maxRequiredAvailableWidth),
    height,
    paddingX,
    paddingY,
  }

  // Distribute vertical band positions cleanly within canvas height
  const tierCount = TIER_DEFINITIONS.length
  const usableHeight = Math.max(200, dimensions.height - dimensions.paddingY * 2)
  const tierGap =
    options.height === undefined
      ? 40
      : Math.max(16, Math.round(usableHeight * 0.038))
  const tierHeight = (usableHeight - tierGap * (tierCount - 1)) / tierCount
  const availableWidth = Math.max(100, dimensions.width - dimensions.paddingX * 2)

  // Calculate layout per tier
  tierEntries.forEach(({ def, tierNodes, widths, totalNodeWidth }, tierIndex) => {
    const count = tierNodes.length
    const tierY = dimensions.paddingY + tierIndex * (tierHeight + tierGap)

    tierBounds.push({
      tier: def.tier,
      nameVi: def.nameVi,
      nameEn: def.nameEn,
      shortName: def.shortName,
      y: tierY,
      height: tierHeight,
      nodeCount: count,
    })

    const centerY = tierY + tierHeight / 2

    if (count === 1) {
      const node = tierNodes[0]
      nodePositions.set(node.id, {
        id: node.id,
        x: dimensions.width / 2,
        y: centerY,
        width: widths[0],
        height: DEFAULT_NODE_HEIGHT,
        tier: def.tier,
        node,
      })
    } else if (count > 1) {
      const gap = Math.max(MIN_NODE_GAP, (availableWidth - totalNodeWidth) / (count + 1))
      let cursorX = dimensions.paddingX + gap

      tierNodes.forEach((node, index) => {
        const cardWidth = widths[index]
        const x = cursorX + cardWidth / 2
        cursorX += cardWidth + gap

        nodePositions.set(node.id, {
          id: node.id,
          x,
          y: centerY,
          width: cardWidth,
          height: DEFAULT_NODE_HEIGHT,
          tier: def.tier,
          node,
        })
      })
    }
  })

  return {
    nodePositions,
    dimensions,
    tierBounds,
  }
}
