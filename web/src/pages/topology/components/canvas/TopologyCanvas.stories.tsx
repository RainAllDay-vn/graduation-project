import type { Meta, StoryObj } from '@storybook/react-vite'
import type { DeviceSummary, LinkSummary } from '@/api/topology'
import { TopologyCanvas } from './TopologyCanvas'
import { sampleNodes, sampleLinks } from './mockTopologyData'

const meta: Meta<typeof TopologyCanvas> = {
  title: 'Topology/Canvas/TopologyCanvas',
  component: TopologyCanvas,
  parameters: {
    layout: 'fullscreen',
  },
  tags: ['autodocs'],
}

export default meta
type Story = StoryObj<typeof TopologyCanvas>

/**
 * Story 1: LayerHierarchyDark
 * Validates the complete 5-layer stacking architecture in Dark Mode:
 * Layer 1: TierBands (Guidelines, dashed enclosures, monospace bilingual titles)
 * Layer 2: TopologyEdge (Curved Bézier trunk links & port anchor dots)
 * Layer 3: TopologyBeacon (Concentric animated beacon rings beneath node cards)
 * Layer 4: TopologyNode (Node cards, status backgrounds, site borders, access leaf badges)
 * Floating HTML Overlays:
 * - Top-Right: ViewportControls (+, −, FIT)
 * - Bottom-Left: SiteLegend (SITE-1 to SITE-4 swatches with quick-focus chips)
 */
export const LayerHierarchyDark: Story = {
  args: {
    nodes: sampleNodes,
    links: sampleLinks,
    width: 1200,
    height: 680,
    locale: 'vi',
    focusNodeId: 'CORE-02',
    blastRadiusLinkIds: ['L-I2-C2', 'L-C2-A2', 'L-C2-A3'],
    selectedLinkId: 'L-P1-C2',
    showLegend: true,
    showControls: true,
    zoom: 1.0,
  },
  render: (args) => (
    <div className="dark w-full h-[680px] bg-[#0b0f19] p-4 flex items-center justify-center">
      <div className="w-[1200px] h-[680px] border border-slate-800 rounded-xl overflow-hidden shadow-2xl relative">
        <TopologyCanvas {...args} />
      </div>
    </div>
  ),
}

/**
 * Story 2: LayerHierarchyLight
 * Validates the complete 5-layer visual hierarchy under Light Mode NOC tokens:
 * Ensures contrast on white/slate-50 background, dark borders, and legible typography.
 */
export const LayerHierarchyLight: Story = {
  args: {
    nodes: sampleNodes,
    links: sampleLinks,
    width: 1200,
    height: 680,
    locale: 'vi',
    focusNodeId: 'CORE-02',
    blastRadiusLinkIds: ['L-I2-C2', 'L-C2-A2', 'L-C2-A3'],
    selectedLinkId: 'L-P1-C2',
    showLegend: true,
    showControls: true,
    zoom: 1.0,
  },
  render: (args) => (
    <div className="w-full h-[680px] bg-slate-100 p-4 flex items-center justify-center">
      <div className="w-[1200px] h-[680px] border border-slate-300 rounded-xl overflow-hidden shadow-xl relative">
        <TopologyCanvas {...args} />
      </div>
    </div>
  ),
}

/**
 * Story 3: SiteQuickFocus
 * Demonstrates Stylebook §4.4 quick-focus interaction:
 * When SITE-2 is selected, routers from SITE-1, SITE-3, and SITE-4 are dimmed to 20% opacity,
 * highlighting the physical failure and redundancy boundary within SITE-2.
 */
export const SiteQuickFocus: Story = {
  args: {
    nodes: sampleNodes,
    links: sampleLinks,
    width: 1200,
    height: 680,
    locale: 'vi',
    selectedSite: 'SITE-2',
    focusNodeId: 'CORE-02',
    showLegend: true,
    showControls: true,
    zoom: 1.0,
  },
  render: (args) => (
    <div className="dark w-full h-[680px] bg-[#0b0f19] p-4 flex items-center justify-center">
      <div className="w-[1200px] h-[680px] border border-slate-800 rounded-xl overflow-hidden shadow-2xl relative">
        <TopologyCanvas {...args} />
      </div>
    </div>
  ),
}

/**
 * Story 4: MultiBeaconLayers
 * Demonstrates multiple nodes with beacon rings rendered on Layer 3 (e.g. CORE-02 and AGG-01).
 * Validates that beacon rings cleanly pass beneath both node bodies while hovering above edge paths.
 */
export const MultiBeaconLayers: Story = {
  args: {
    nodes: sampleNodes,
    links: sampleLinks,
    width: 1200,
    height: 680,
    locale: 'vi',
    focusedNodeIds: ['CORE-01', 'CORE-02'],
    showLegend: true,
    showControls: true,
    zoom: 1.15,
  },
  render: (args) => (
    <div className="dark w-full h-[680px] bg-[#0b0f19] p-4 flex items-center justify-center">
      <div className="w-[1200px] h-[680px] border border-slate-800 rounded-xl overflow-hidden shadow-2xl relative">
        <TopologyCanvas {...args} />
      </div>
    </div>
  ),
}

/**
 * Story 5: InteractivePanZoom (Step 5.1)
 * Full interactive pan & zoom playground:
 * - Mouse drag on empty canvas background: Smooth continuous panning with grab/grabbing cursor.
 * - Mouse wheel: Smooth zoom centered precisely around the mouse cursor position.
 * - Viewport controls (+, −, FIT): Zoom in (+20%), zoom out (-20%), and reset to fit.
 * - Double click canvas: Automatically centers and fits the canvas to view.
 */
export const InteractivePanZoom: Story = {
  args: {
    nodes: sampleNodes,
    links: sampleLinks,
    width: 1200,
    height: 680,
    locale: 'vi',
    focusNodeId: 'CORE-02',
    showLegend: true,
    showControls: true,
  },
  render: (args) => (
    <div className="dark w-full h-[680px] bg-[#0b0f19] p-4 flex items-center justify-center">
      <div className="w-[1200px] h-[680px] border border-slate-800 rounded-xl overflow-hidden shadow-2xl relative">
        <TopologyCanvas {...args} />
      </div>
    </div>
  ),
}

/**
 * Story 6: ZoomedInState (Step 5.1)
 * Validates canvas at 1.6x zoom level with pan offset focused on Tier 2 Core Backbones.
 */
export const ZoomedInState: Story = {
  args: {
    nodes: sampleNodes,
    links: sampleLinks,
    width: 1200,
    height: 680,
    locale: 'vi',
    focusNodeId: 'CORE-02',
    showLegend: true,
    showControls: true,
    zoom: 1.6,
    pan: { x: -250, y: -120 },
  },
  render: (args) => (
    <div className="dark w-full h-[680px] bg-[#0b0f19] p-4 flex items-center justify-center">
      <div className="w-[1200px] h-[680px] border border-slate-800 rounded-xl overflow-hidden shadow-2xl relative">
        <TopologyCanvas {...args} />
      </div>
    </div>
  ),
}

/**
 * Story 7: ZoomedOutState (Step 5.1)
 * Validates canvas zoomed out to 0.6x (60%) overview perspective.
 */
export const ZoomedOutState: Story = {
  args: {
    nodes: sampleNodes,
    links: sampleLinks,
    width: 1200,
    height: 680,
    locale: 'vi',
    showLegend: true,
    showControls: true,
    zoom: 0.6,
    pan: { x: 80, y: 40 },
  },
  render: (args) => (
    <div className="dark w-full h-[680px] bg-[#0b0f19] p-4 flex items-center justify-center">
      <div className="w-[1200px] h-[680px] border border-slate-800 rounded-xl overflow-hidden shadow-2xl relative">
        <TopologyCanvas {...args} />
      </div>
    </div>
  ),
}

/**
 * Story 8: NodeSelectionAndBeacon (Step 5.2)
 * Demonstrates interactive node selection and double concentric radar beacon animations:
 * - Single click node: Toggles node selection with outer halo and Layer 3 radar beacon rings.
 * - Double click node: Centers viewport (`panToPoint`) and activates beacon focus reticle.
 */
export const NodeSelectionAndBeacon: Story = {
  args: {
    nodes: sampleNodes,
    links: sampleLinks,
    width: 1200,
    height: 680,
    locale: 'vi',
    selectedNodeId: 'CORE-01',
    showLegend: true,
    showControls: true,
  },
  render: (args) => (
    <div className="dark w-full h-[680px] bg-[#0b0f19] p-4 flex items-center justify-center">
      <div className="w-[1200px] h-[680px] border border-slate-800 rounded-xl overflow-hidden shadow-2xl relative">
        <TopologyCanvas {...args} />
      </div>
    </div>
  ),
}

/**
 * Story 9: KHop1HopGhost (Step 5.3)
 * Demonstrates 1-Hop BFS Ego-Network around epicenter CORE-02:
 * - Direct 1-hop neighbors (PEER-01, IGW-02, AGG-02, AGG-03) and connecting links remain at 100% opacity.
 * - All devices and links beyond distance 1 are dimmed to 0.15 ghost opacity.
 */
export const KHop1HopGhost: Story = {
  args: {
    nodes: sampleNodes,
    links: sampleLinks,
    width: 1200,
    height: 680,
    locale: 'vi',
    focusNodeId: 'CORE-02',
    kHop: 1,
    filterMode: 'ghost',
    showLegend: true,
    showControls: true,
    showKHopControls: true,
  },
  render: (args) => (
    <div className="dark w-full h-[680px] bg-[#0b0f19] p-4 flex items-center justify-center">
      <div className="w-[1200px] h-[680px] border border-slate-800 rounded-xl overflow-hidden shadow-2xl relative">
        <TopologyCanvas {...args} />
      </div>
    </div>
  ),
}

/**
 * Story 10: KHop2HopGhost (Step 5.3)
 * Demonstrates 2-Hop BFS Ego-Network around epicenter CORE-02:
 * - Expands visible perimeter to include 2nd-degree neighbors (CORE-01, IGW-01, AGG-01, EXCH-02, EXCH-03).
 */
export const KHop2HopGhost: Story = {
  args: {
    nodes: sampleNodes,
    links: sampleLinks,
    width: 1200,
    height: 680,
    locale: 'vi',
    focusNodeId: 'CORE-02',
    kHop: 2,
    filterMode: 'ghost',
    showLegend: true,
    showControls: true,
    showKHopControls: true,
  },
  render: (args) => (
    <div className="dark w-full h-[680px] bg-[#0b0f19] p-4 flex items-center justify-center">
      <div className="w-[1200px] h-[680px] border border-slate-800 rounded-xl overflow-hidden shadow-2xl relative">
        <TopologyCanvas {...args} />
      </div>
    </div>
  ),
}

/**
 * Story 11: KHop1HopPrune (Step 5.3)
 * Demonstrates 1-Hop Prune Mode:
 * - Fully hides devices and links beyond 1-hop distance from the SVG canvas (display: 'none').
 */
export const KHop1HopPrune: Story = {
  args: {
    nodes: sampleNodes,
    links: sampleLinks,
    width: 1200,
    height: 680,
    locale: 'vi',
    focusNodeId: 'CORE-02',
    kHop: 1,
    filterMode: 'prune',
    showLegend: true,
    showControls: true,
    showKHopControls: true,
  },
  render: (args) => (
    <div className="dark w-full h-[680px] bg-[#0b0f19] p-4 flex items-center justify-center">
      <div className="w-[1200px] h-[680px] border border-slate-800 rounded-xl overflow-hidden shadow-2xl relative">
        <TopologyCanvas {...args} />
      </div>
    </div>
  ),
}

/**
 * Story 12: EdgeSelectionAndTooltip (Step 5.4)
 * Demonstrates link selection (highlighted with #1d4ed8 stroke and pulsing #38bdf8 halo)
 * along with rich contextual floating tooltips.
 */
export const EdgeSelectionAndTooltip: Story = {
  args: {
    nodes: sampleNodes,
    links: sampleLinks,
    width: 1200,
    height: 680,
    locale: 'vi',
    selectedLinkId: 'L-P1-C2',
    showLegend: true,
    showControls: true,
    showTooltip: true,
  },
  render: (args) => (
    <div className="dark w-full h-[680px] bg-[#0b0f19] p-4 flex items-center justify-center">
      <div className="w-[1200px] h-[680px] border border-slate-800 rounded-xl overflow-hidden shadow-2xl relative">
        <TopologyCanvas {...args} />
      </div>
    </div>
  ),
}

/**
 * Story 13: InteractiveNodeDragging (Step 5.5)
 * Demonstrates free-form node dragging (Stylebook §3.3):
 * - Grab and move any router across tiers
 * - Connected upstream/downstream and ring edges follow dynamically in real-time
 * - ViewportControls provides a 'ĐẶT LẠI' (Reset) button once nodes have moved
 */
export const InteractiveNodeDragging: Story = {
  args: {
    nodes: sampleNodes,
    links: sampleLinks,
    width: 1200,
    height: 680,
    locale: 'vi',
    focusNodeId: 'CORE-02',
    showLegend: true,
    showControls: true,
    showTooltip: true,
  },
  render: (args) => (
    <div className="dark w-full h-[680px] bg-[#0b0f19] p-4 flex items-center justify-center">
      <div className="w-[1200px] h-[680px] border border-slate-800 rounded-xl overflow-hidden shadow-2xl relative">
        <TopologyCanvas {...args} />
      </div>
    </div>
  ),
}

/**
 * Story 14: LevelOfDetailFar (Step 5.5b / Stylebook §3.2)
 * Demonstrates Far Level of Detail (Mức xa):
 * - Router cards collapse into compact status color blocks (text labels hidden)
 * - Healthy node blocks brighten one step to detach cleanly from dark canvas background
 * - Trunk links collapse to uniform hairline strokes without utilization dash patterns
 * - Rich contextual hover tooltips remain 100% active on both nodes and edges
 */
export const LevelOfDetailFar: Story = {
  args: {
    nodes: sampleNodes,
    links: sampleLinks,
    width: 1200,
    height: 680,
    locale: 'vi',
    lod: 'far',
    showLegend: true,
    showControls: true,
    showTooltip: true,
  },
  render: (args) => (
    <div className="dark w-full h-[680px] bg-[#0b0f19] p-4 flex items-center justify-center">
      <div className="w-[1200px] h-[680px] border border-slate-800 rounded-xl overflow-hidden shadow-2xl relative">
        <TopologyCanvas {...args} />
      </div>
    </div>
  ),
}

function buildLargeTopology(): { nodes: DeviceSummary[]; links: LinkSummary[] } {
  const sites = ['SITE-1', 'SITE-2', 'SITE-3', 'SITE-4']
  const nodes: DeviceSummary[] = []
  const links: LinkSummary[] = []

  const igwIds = ['IGW-01', 'IGW-HP-002', 'IGW-DN-003', 'IGW-HUE-004', 'IGW-HCM-005']
  igwIds.forEach((id, i) => {
    nodes.push({
      id,
      name: `Border Gateway ${id}`,
      layer: 'IGW',
      region: 'National',
      site: sites[i % sites.length],
      ipAddress: `10.10.0.${i + 1}`,
      model: 'Cisco ASR-9922',
      status: i === 3 ? 'DEGRADED' : 'ACTIVE',
      accessDeviceCount: 0,
      accessErrorCount: 0,
    })
  })

  const coreIds: string[] = []
  for (let i = 1; i <= 24; i++) {
    const id = `CORE-${i <= 6 ? 'HN' : i <= 12 ? 'HP' : i <= 18 ? 'DN' : 'HUE'}-${String(i).padStart(3, '0')}`
    coreIds.push(id)
    nodes.push({
      id,
      name: `Core Backbone ${id}`,
      layer: 'CORE',
      region: 'National',
      site: sites[i % sites.length],
      ipAddress: `10.20.0.${i}`,
      model: 'Nokia 7750 SR',
      status: i === 10 ? 'DEGRADED' : 'ACTIVE',
      accessDeviceCount: 0,
      accessErrorCount: 0,
    })
  }

  const aggIds: string[] = []
  for (let i = 1; i <= 71; i++) {
    const id = `AGG-${i <= 18 ? 'CT' : i <= 36 ? 'DN' : i <= 54 ? 'HN' : 'HUE'}-${String(i).padStart(3, '0')}`
    aggIds.push(id)
    nodes.push({
      id,
      name: `Aggregation Router ${id}`,
      layer: 'AGGREGATION',
      region: 'Metro',
      site: sites[i % sites.length],
      ipAddress: `10.100.1.${i}`,
      model: 'Nokia 7750 SR',
      status: i % 19 === 0 ? 'CRITICAL' : i % 13 === 0 ? 'DEGRADED' : 'ACTIVE',
      accessDeviceCount: 15 + (i % 12),
      accessErrorCount: i % 19 === 0 ? 2 : 0,
    })
  }

  let linkSeq = 1
  igwIds.forEach((igwId, idx) => {
    for (let j = 0; j < 5; j++) {
      const targetCore = coreIds[(idx * 5 + j) % coreIds.length]
      links.push({
        linkId: `L-IGW-${linkSeq++}`,
        sourceDeviceId: igwId,
        targetDeviceId: targetCore,
        sourcePort: `HundredGig0/1/${j + 1}`,
        targetPort: `HundredGig0/2/${idx + 1}`,
        linkType: 'PHYSICAL_FIBER',
        capacityGbps: 100,
        operStatus: 'UP',
        utilizationPercent: 35 + ((linkSeq * 7) % 50),
      })
    }
  })

  aggIds.forEach((aggId, idx) => {
    const primaryCore = coreIds[idx % coreIds.length]
    const secondaryCore = coreIds[(idx + 3) % coreIds.length]
    links.push({
      linkId: `L-CORE-${linkSeq++}`,
      sourceDeviceId: primaryCore,
      targetDeviceId: aggId,
      sourcePort: `HundredGig0/3/${(idx % 8) + 1}`,
      targetPort: 'HundredGig0/0/1',
      linkType: 'PHYSICAL_FIBER',
      capacityGbps: 100,
      operStatus: idx % 23 === 0 ? 'DEGRADED' : 'UP',
      utilizationPercent: 40 + ((idx * 5) % 45),
    })
    links.push({
      linkId: `L-CORE-${linkSeq++}`,
      sourceDeviceId: secondaryCore,
      targetDeviceId: aggId,
      sourcePort: `HundredGig0/3/${((idx + 2) % 8) + 1}`,
      targetPort: 'HundredGig0/0/2',
      linkType: 'PHYSICAL_FIBER',
      capacityGbps: 40,
      operStatus: 'UP',
      utilizationPercent: 20 + ((idx * 3) % 40),
      isBackup: idx % 4 === 0,
    })
  })

  return { nodes, links }
}

const largeTopologyData = buildLargeTopology()

/**
 * Story 15: LargeTopology100Nodes
 * Reproduces a 100-device / 167-link stratified topology (5 IGW, 24 CORE, 71 AGGREGATION):
 * - Opens at readable 1:1 scale centered horizontally instead of shrinking all 100 nodes into view
 * - Drag anywhere on canvas or over links to pan smoothly; scroll to zoom around cursor
 * - Click FIT to zoom out to full-network overview (LOD far), and 1:1 to return to readable detail
 */
export const LargeTopology100Nodes: Story = {
  args: {
    nodes: largeTopologyData.nodes,
    links: largeTopologyData.links,
    locale: 'vi',
    showLegend: true,
    showControls: true,
    showTooltip: true,
  },
  render: (args) => (
    <div className="w-full h-[760px] bg-slate-100 p-4 flex items-center justify-center">
      <div className="w-full h-full border border-slate-300 rounded-xl overflow-hidden shadow-xl relative">
        <TopologyCanvas {...args} />
      </div>
    </div>
  ),
}
