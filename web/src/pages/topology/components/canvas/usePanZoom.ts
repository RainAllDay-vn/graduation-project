import { useCallback, useEffect, useMemo, useRef, useState } from 'react'

export interface PanZoomTransform {
  x: number
  y: number
  k: number
}

export interface ViewportSize {
  width: number
  height: number
}

export interface UsePanZoomOptions {
  /** Minimum zoom scale factor floor (default: 0.4; dynamically lowered when FIT requires smaller scale) */
  minZoom?: number
  /** Maximum zoom scale factor (default: 2.5 = 250%) */
  maxZoom?: number
  /** Explicit controlled initial transform */
  initialTransform?: PanZoomTransform
  /** Callback fired whenever the viewport transform updates */
  onTransformChange?: (transform: PanZoomTransform) => void
  /** Full world layout dimensions */
  dimensions?: { width: number; height: number }
  /** Fallback viewport size before ResizeObserver measures the container */
  viewportFallback?: ViewportSize
  /** Optional world point to center on initial uncontrolled load for large graphs */
  initialFocusPoint?: { x: number; y: number } | null
  /** Disable pan and zoom interactions */
  disabled?: boolean
}

export const DEFAULT_TRANSFORM: PanZoomTransform = { x: 0, y: 0, k: 1 }

const DRAG_PAN_THRESHOLD_PX = 4

export function usePanZoom({
  minZoom = 0.4,
  maxZoom = 2.5,
  initialTransform,
  onTransformChange,
  dimensions = { width: 1200, height: 780 },
  viewportFallback,
  initialFocusPoint = null,
  disabled = false,
}: UsePanZoomOptions = {}) {
  const fallbackViewport: ViewportSize = useMemo(
    () => ({
      width: viewportFallback?.width ?? Math.min(1200, dimensions.width),
      height: viewportFallback?.height ?? dimensions.height,
    }),
    [viewportFallback?.width, viewportFallback?.height, dimensions.width, dimensions.height]
  )

  const [measuredViewport, setMeasuredViewport] = useState<ViewportSize | null>(null)
  const viewportSize = measuredViewport ?? fallbackViewport

  const [hasUserInteracted, setHasUserInteracted] = useState(false)
  const [userTransform, setUserTransform] = useState<PanZoomTransform>(
    () => initialTransform ?? DEFAULT_TRANSFORM
  )
  const [isPointerTracking, setIsPointerTracking] = useState(false)
  const [isPanning, setIsPanning] = useState(false)
  const [isTransitioning, setIsTransitioning] = useState(false)

  const containerRef = useRef<HTMLDivElement | null>(null)
  const svgRef = useRef<SVGSVGElement | null>(null)

  const dragStartRef = useRef<{
    clientX: number
    clientY: number
    startX: number
    startY: number
    hasMoved: boolean
  } | null>(null)
  const wasPannedRef = useRef(false)
  const panCooldownTimerRef = useRef<number | null>(null)

  // Observe container viewport size via ResizeObserver
  useEffect(() => {
    const container = containerRef.current
    if (!container || typeof ResizeObserver === 'undefined') return

    const observer = new ResizeObserver((entries) => {
      for (const entry of entries) {
        const w = Math.round(entry.contentRect.width)
        const h = Math.round(entry.contentRect.height)
        if (w > 0 && h > 0) {
          setMeasuredViewport((prev) =>
            prev && prev.width === w && prev.height === h ? prev : { width: w, height: h }
          )
        }
      }
    })
    observer.observe(container)

    return () => {
      observer.disconnect()
    }
  }, [])

  // Compute dynamic fit scale & minZoom floor so arbitrarily large topologies can FIT cleanly
  const fitMetrics = useMemo(() => {
    const pad = 24
    const usableW = Math.max(80, viewportSize.width - pad * 2)
    const usableH = Math.max(80, viewportSize.height - pad * 2)
    const rawFitK = Math.min(
      1,
      usableW / Math.max(1, dimensions.width),
      usableH / Math.max(1, dimensions.height)
    )
    const effectiveMinZoom = Math.min(minZoom, Math.max(0.04, rawFitK * 0.8), 0.08)
    const fitK = Number(Math.max(effectiveMinZoom, Math.min(maxZoom, rawFitK)).toFixed(3))
    const fitX = Number(((viewportSize.width - dimensions.width * fitK) / 2).toFixed(2))
    const fitY = Number(((viewportSize.height - dimensions.height * fitK) / 2).toFixed(2))

    return {
      effectiveMinZoom,
      fitTransform: { x: fitX, y: fitY, k: fitK },
    }
  }, [viewportSize.width, viewportSize.height, dimensions.width, dimensions.height, minZoom, maxZoom])

  // Clamp pan coordinates softly so users can inspect edge nodes without losing the canvas off-screen
  const clampTransform = useCallback(
    (candidate: PanZoomTransform): PanZoomTransform => {
      const clampedK = Math.max(
        fitMetrics.effectiveMinZoom,
        Math.min(maxZoom, Number(candidate.k.toFixed(3)))
      )

      const contentW = dimensions.width * clampedK
      const contentH = dimensions.height * clampedK
      const marginX = Math.min(120, viewportSize.width * 0.35)
      const marginY = Math.min(100, viewportSize.height * 0.35)

      const minX = marginX - contentW
      const maxX = viewportSize.width - marginX
      const minY = marginY - contentH
      const maxY = viewportSize.height - marginY

      const clampedX = Math.max(Math.min(minX, maxX), Math.min(Math.max(minX, maxX), candidate.x))
      const clampedY = Math.max(Math.min(minY, maxY), Math.min(Math.max(minY, maxY), candidate.y))

      return {
        x: Number(clampedX.toFixed(2)),
        y: Number(clampedY.toFixed(2)),
        k: clampedK,
      }
    },
    [
      fitMetrics.effectiveMinZoom,
      maxZoom,
      dimensions.width,
      dimensions.height,
      viewportSize.width,
      viewportSize.height,
    ]
  )

  // Readable 1:1 initial camera framing for uncontrolled topologies (no forced shrink-to-fit)
  const readableInitialTransform = useMemo(() => {
    const k =
      dimensions.height <= viewportSize.height + 60
        ? 1
        : Number(
            Math.max(0.85, Math.min(1, (viewportSize.height - 16) / dimensions.height)).toFixed(3)
          )

    const targetX = initialFocusPoint?.x ?? dimensions.width / 2
    const targetY = initialFocusPoint?.y ?? dimensions.height / 2

    const initialX = viewportSize.width / 2 - targetX * k
    const initialY = viewportSize.height / 2 - targetY * k

    return clampTransform({ x: initialX, y: initialY, k })
  }, [
    dimensions.width,
    dimensions.height,
    viewportSize.width,
    viewportSize.height,
    initialFocusPoint?.x,
    initialFocusPoint?.y,
    clampTransform,
  ])

  const activeTransform = initialTransform ?? (hasUserInteracted ? userTransform : readableInitialTransform)

  const transformRef = useRef<PanZoomTransform>(activeTransform)
  useEffect(() => {
    transformRef.current = activeTransform
  }, [activeTransform])

  // Helper: Convert client coordinates to SVG viewport coordinates (1:1 CSS pixels)
  const clientToSvgPoint = useCallback((clientX: number, clientY: number) => {
    const svg = svgRef.current
    if (!svg) return { x: 0, y: 0 }
    const pt = svg.createSVGPoint()
    pt.x = clientX
    pt.y = clientY
    const ctm = svg.getScreenCTM()
    if (!ctm) return { x: 0, y: 0 }
    const inv = ctm.inverse()
    const svgPt = pt.matrixTransform(inv)
    return { x: svgPt.x, y: svgPt.y }
  }, [])

  // Update transform with bounds clamping
  const updateTransform = useCallback(
    (newTransform: PanZoomTransform, triggerTransition = false, skipClamp = false) => {
      const next = skipClamp
        ? {
            x: Number(newTransform.x.toFixed(2)),
            y: Number(newTransform.y.toFixed(2)),
            k: Math.max(
              fitMetrics.effectiveMinZoom,
              Math.min(maxZoom, Number(newTransform.k.toFixed(3)))
            ),
          }
        : clampTransform(newTransform)

      transformRef.current = next
      setHasUserInteracted(true)
      setIsTransitioning(triggerTransition)
      setUserTransform(next)
      onTransformChange?.(next)
    },
    [fitMetrics.effectiveMinZoom, maxZoom, clampTransform, onTransformChange]
  )

  // Zoom centered at an arbitrary SVG viewport point (svgX, svgY)
  const zoomAtPoint = useCallback(
    (nextK: number, svgX: number, svgY: number, smooth = false) => {
      const { x, y, k } = transformRef.current
      const clampedNextK = Math.max(fitMetrics.effectiveMinZoom, Math.min(maxZoom, nextK))
      if (Math.abs(clampedNextK - k) < 0.001) return

      const factor = clampedNextK / k
      const newX = svgX - (svgX - x) * factor
      const newY = svgY - (svgY - y) * factor

      updateTransform({ x: newX, y: newY, k: clampedNextK }, smooth)
    },
    [fitMetrics.effectiveMinZoom, maxZoom, updateTransform]
  )

  // Zoom In (+20%) centered on visible viewport midpoint
  const zoomIn = useCallback(() => {
    const { k } = transformRef.current
    const nextK = Math.min(maxZoom, k * 1.2)
    zoomAtPoint(nextK, viewportSize.width / 2, viewportSize.height / 2, true)
  }, [maxZoom, zoomAtPoint, viewportSize.width, viewportSize.height])

  // Zoom Out (-20%) centered on visible viewport midpoint
  const zoomOut = useCallback(() => {
    const { k } = transformRef.current
    const nextK = Math.max(fitMetrics.effectiveMinZoom, k / 1.2)
    zoomAtPoint(nextK, viewportSize.width / 2, viewportSize.height / 2, true)
  }, [fitMetrics.effectiveMinZoom, zoomAtPoint, viewportSize.width, viewportSize.height])

  // Fit entire topology inside the visible viewport (FIT button)
  const resetZoom = useCallback(() => {
    updateTransform(fitMetrics.fitTransform, true, true)
  }, [fitMetrics.fitTransform, updateTransform])

  // Reset to 1:1 (100%) readable inspection scale around current viewport center
  const resetToOneToOne = useCallback(() => {
    const { x, y, k } = transformRef.current
    const worldCenterX = (viewportSize.width / 2 - x) / k
    const worldCenterY = (viewportSize.height / 2 - y) / k
    const nextX = viewportSize.width / 2 - worldCenterX
    const nextY = viewportSize.height / 2 - worldCenterY
    updateTransform({ x: nextX, y: nextY, k: 1 }, true)
  }, [viewportSize.width, viewportSize.height, updateTransform])

  // Pan to center a world point (x, y) in the visible viewport
  const panToPoint = useCallback(
    (targetX: number, targetY: number, targetK?: number) => {
      const currentK = transformRef.current.k
      const k = targetK ?? (currentK < 0.85 ? 1 : currentK)
      const newX = viewportSize.width / 2 - targetX * k
      const newY = viewportSize.height / 2 - targetY * k
      updateTransform({ x: newX, y: newY, k }, true)
    },
    [viewportSize.width, viewportSize.height, updateTransform]
  )

  // Native non-passive Wheel Event handler for cursor-centered zoom & trackpad/Shift horizontal pan
  useEffect(() => {
    const container = containerRef.current
    if (!container || disabled) return

    const handleWheel = (e: WheelEvent) => {
      e.preventDefault()

      // Trackpad horizontal swipe or Shift+wheel -> smooth pan
      const isHorizontalPan =
        e.shiftKey || (!e.ctrlKey && !e.metaKey && Math.abs(e.deltaX) > Math.abs(e.deltaY))

      if (isHorizontalPan) {
        const dx = e.deltaX !== 0 ? -e.deltaX : -e.deltaY
        const dy = e.shiftKey && e.deltaX === 0 ? 0 : -e.deltaY
        const { x, y, k } = transformRef.current
        updateTransform({ x: x + dx, y: y + dy, k }, false)
        return
      }

      const svgPt = clientToSvgPoint(e.clientX, e.clientY)
      const currentK = transformRef.current.k

      const delta = -e.deltaY
      if (delta === 0) return
      const zoomFactor = delta > 0 ? 1.1 : 0.9
      const nextK = currentK * zoomFactor

      zoomAtPoint(nextK, svgPt.x, svgPt.y, false)
    }

    container.addEventListener('wheel', handleWheel, { passive: false })
    return () => {
      container.removeEventListener('wheel', handleWheel)
    }
  }, [disabled, clientToSvgPoint, zoomAtPoint, updateTransform])

  // Mouse Down handler to initiate canvas panning (allows starting on edges; nodes handle their own drag)
  const handleMouseDown = useCallback(
    (e: React.MouseEvent) => {
      if (disabled) return
      if (e.button !== 0 && e.button !== 1) return

      const target = e.target as HTMLElement | SVGElement
      const isInteractive =
        target.closest('button') ||
        target.closest('[data-interactive="true"]') ||
        target.closest('.topology-node-group') ||
        target.closest('[data-testid="topology-viewport-controls"]') ||
        target.closest('[data-testid="topology-site-legend"]') ||
        target.closest('[data-testid="topology-khop-controls"]') ||
        target.closest('[data-testid="blast-radius-badge"]')

      if (isInteractive) return

      setIsTransitioning(false)
      setIsPointerTracking(true)
      wasPannedRef.current = false
      dragStartRef.current = {
        clientX: e.clientX,
        clientY: e.clientY,
        startX: transformRef.current.x,
        startY: transformRef.current.y,
        hasMoved: false,
      }
    },
    [disabled]
  )

  // Global mousemove and mouseup listeners while dragging
  useEffect(() => {
    if (!isPointerTracking) return

    const handleMouseMove = (e: MouseEvent) => {
      const start = dragStartRef.current
      if (!start) return

      const rawDx = e.clientX - start.clientX
      const rawDy = e.clientY - start.clientY

      if (!start.hasMoved) {
        if (Math.hypot(rawDx, rawDy) <= DRAG_PAN_THRESHOLD_PX) return
        start.hasMoved = true
        wasPannedRef.current = true
        setIsPanning(true)
      }

      const svg = svgRef.current
      const ctm = svg?.getScreenCTM()
      const scaleX = ctm?.a || 1
      const scaleY = ctm?.d || 1

      const deltaX = rawDx / scaleX
      const deltaY = rawDy / scaleY

      updateTransform(
        {
          x: start.startX + deltaX,
          y: start.startY + deltaY,
          k: transformRef.current.k,
        },
        false
      )
    }

    const handleMouseUp = () => {
      if (dragStartRef.current?.hasMoved) {
        if (panCooldownTimerRef.current !== null) {
          window.clearTimeout(panCooldownTimerRef.current)
        }
        panCooldownTimerRef.current = window.setTimeout(() => {
          wasPannedRef.current = false
          panCooldownTimerRef.current = null
        }, 100)
      }
      setIsPanning(false)
      setIsPointerTracking(false)
      dragStartRef.current = null
    }

    window.addEventListener('mousemove', handleMouseMove)
    window.addEventListener('mouseup', handleMouseUp)

    return () => {
      window.removeEventListener('mousemove', handleMouseMove)
      window.removeEventListener('mouseup', handleMouseUp)
    }
  }, [isPointerTracking, updateTransform])

  // Cleanup cooldown timer on unmount
  useEffect(() => {
    return () => {
      if (panCooldownTimerRef.current !== null) {
        window.clearTimeout(panCooldownTimerRef.current)
      }
    }
  }, [])

  // Double click on canvas background triggers Fit to Viewport
  const handleDoubleClick = useCallback(
    (e: React.MouseEvent) => {
      if (disabled) return
      const target = e.target as HTMLElement | SVGElement
      const isInteractive =
        target.closest('button') ||
        target.closest('.topology-node-group') ||
        target.closest('.topology-node') ||
        target.closest('[data-node-id]') ||
        target.closest('.topology-edge-group')
      if (!isInteractive) {
        resetZoom()
      }
    },
    [disabled, resetZoom]
  )

  return {
    transform: activeTransform,
    viewportSize,
    isPanning,
    isTransitioning,
    containerRef,
    svgRef,
    zoomIn,
    zoomOut,
    resetZoom,
    resetToOneToOne,
    panToPoint,
    setTransform: updateTransform,
    handleMouseDown,
    handleDoubleClick,
    wasRecentlyPanned: useCallback(() => wasPannedRef.current, []),
    canZoomIn: activeTransform.k < maxZoom,
    canZoomOut: activeTransform.k > fitMetrics.effectiveMinZoom,
    minZoom: fitMetrics.effectiveMinZoom,
  }
}
