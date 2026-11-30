import { AlertTriangle, ArrowRight, X } from 'lucide-react'
import type { IncidentSummary, Severity } from '@/api/incidents'

export interface IncidentAlertBannerProps {
  alerts: IncidentSummary[]
  locale?: 'vi' | 'en'
  onDismiss: (incidentId: string) => void
  onInvestigate: (incidentId: string) => void
}

function getSeverityStyle(severity: Severity, locale: 'vi' | 'en') {
  const isEn = locale === 'en'
  switch (severity) {
    case 'CRITICAL':
      return {
        label: isEn ? 'CRITICAL' : 'KHẨN CẤP',
        border: 'border-rose-500/70 dark:border-rose-500/60',
        accent: 'bg-rose-500',
        badge: 'bg-rose-100 dark:bg-rose-950/70 text-rose-800 dark:text-rose-200 border border-rose-300 dark:border-rose-800',
        icon: 'text-rose-600 dark:text-rose-400',
      }
    case 'ERROR':
      return {
        label: isEn ? 'HIGH' : 'NGHIÊM TRỌNG',
        border: 'border-orange-500/70 dark:border-orange-500/60',
        accent: 'bg-orange-500',
        badge: 'bg-orange-100 dark:bg-orange-950/70 text-orange-800 dark:text-orange-200 border border-orange-300 dark:border-orange-800',
        icon: 'text-orange-600 dark:text-orange-400',
      }
    case 'WARNING':
      return {
        label: isEn ? 'WARNING' : 'CẢNH BÁO',
        border: 'border-amber-500/70 dark:border-amber-500/60',
        accent: 'bg-amber-500',
        badge: 'bg-amber-100 dark:bg-amber-950/70 text-amber-800 dark:text-amber-200 border border-amber-300 dark:border-amber-800',
        icon: 'text-amber-600 dark:text-amber-400',
      }
    default:
      return {
        label: isEn ? 'INFO' : 'THÔNG TIN',
        border: 'border-blue-500/70 dark:border-blue-500/60',
        accent: 'bg-blue-500',
        badge: 'bg-blue-100 dark:bg-blue-950/70 text-blue-800 dark:text-blue-200 border border-blue-300 dark:border-blue-800',
        icon: 'text-blue-600 dark:text-blue-400',
      }
  }
}

export function IncidentAlertBanner({
  alerts,
  locale = 'vi',
  onDismiss,
  onInvestigate,
}: IncidentAlertBannerProps) {
  if (alerts.length === 0) {
    return null
  }

  const isEn = locale === 'en'

  return (
    <div
      className="fixed top-[72px] right-4 z-50 flex flex-col gap-2.5 w-[380px] max-w-[calc(100vw-2rem)] pointer-events-none"
      aria-live="assertive"
      data-testid="live-incident-alert-container"
    >
      {alerts.map((alert) => {
        const style = getSeverityStyle(alert.severity, locale)
        return (
          <div
            key={alert.id}
            role="alert"
            data-testid={`live-incident-alert-${alert.id}`}
            className={`pointer-events-auto relative overflow-hidden rounded-xl border bg-white/95 dark:bg-[#0f172a]/95 backdrop-blur-md shadow-xl transition-all animate-in fade-in slide-in-from-right-4 ${style.border}`}
          >
            <span className={`absolute inset-y-0 left-0 w-1 ${style.accent}`} />

            <div className="pl-4 pr-3 py-3">
              <div className="flex items-start justify-between gap-2">
                <div className="flex items-center gap-2 min-w-0">
                  <AlertTriangle className={`w-4 h-4 shrink-0 ${style.icon}`} />
                  <span className={`font-mono font-extrabold text-[10px] tracking-wider px-1.5 py-0.5 rounded ${style.badge}`}>
                    {style.label}
                  </span>
                  <span className="font-mono text-[11px] font-bold text-[#1d4ed8] dark:text-[#60a5fa] truncate">
                    {alert.id}
                  </span>
                </div>

                <button
                  type="button"
                  onClick={() => onDismiss(alert.id)}
                  aria-label={isEn ? 'Dismiss alert' : 'Đóng cảnh báo'}
                  className="text-slate-400 hover:text-slate-700 dark:hover:text-slate-200 p-0.5 rounded cursor-pointer border-0 bg-transparent"
                >
                  <X className="w-3.5 h-3.5" />
                </button>
              </div>

              <div className="mt-1.5 text-[13px] font-bold text-[#0f172a] dark:text-[#f8fafc] leading-snug">
                {alert.title}
              </div>

              <div className="mt-1 text-[11.5px] text-[#64748b] dark:text-[#94a3b8] font-mono flex items-center gap-1.5 flex-wrap">
                {alert.primaryDeviceId && <span>{alert.primaryDeviceId}</span>}
                {alert.primaryDeviceId && alert.region && <span>·</span>}
                {alert.region && <span>{alert.region}</span>}
              </div>

              <div className="mt-2.5 flex items-center justify-end gap-2">
                <button
                  type="button"
                  onClick={() => onDismiss(alert.id)}
                  className="px-2.5 py-1 rounded-md text-[11.5px] font-semibold text-[#64748b] dark:text-[#94a3b8] hover:bg-slate-100 dark:hover:bg-slate-800 cursor-pointer border-0 bg-transparent transition-colors"
                >
                  {isEn ? 'Dismiss' : 'Bỏ qua'}
                </button>
                <button
                  type="button"
                  onClick={() => onInvestigate(alert.id)}
                  data-testid={`live-incident-investigate-${alert.id}`}
                  className="inline-flex items-center gap-1 px-3 py-1 rounded-md text-[11.5px] font-bold bg-[#1d4ed8] hover:bg-[#1e40af] text-white shadow-xs cursor-pointer border-0 transition-colors"
                >
                  <span>{isEn ? 'Investigate' : 'Điều tra'}</span>
                  <ArrowRight className="w-3.5 h-3.5" />
                </button>
              </div>
            </div>
          </div>
        )
      })}
    </div>
  )
}
