"use client";

import { useMemo, useState } from "react";
import {
  Search, Globe, Phone, Grid3X3, EyeOff, ArrowDownLeft, ArrowUpRight, PhoneMissed,
  MessageCircle, Loader2, RefreshCw, ChevronDown, List, MessagesSquare, Trash2,
  Send, Video, Copy, Check,
} from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { ScrollArea } from "@/components/ui/scroll-area";
import { Tabs, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { Switch } from "@/components/ui/switch";
import { Label } from "@/components/ui/label";
import {
  AlertDialog, AlertDialogAction, AlertDialogCancel, AlertDialogContent,
  AlertDialogDescription, AlertDialogFooter, AlertDialogHeader, AlertDialogTitle,
} from "@/components/ui/alert-dialog";
import {
  Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle,
} from "@/components/ui/dialog";
import {
  formatClock,
  formatDateTime,
  formatDuration,
  prettyUrl,
  timeAgo,
  type DeviceInfo,
  type EventRow,
} from "@/lib/client";
import { cn } from "@/lib/utils";

const TYPE_LABELS: Record<string, string> = {
  SEARCH: "بحث",
  BROWSER: "تصفح",
  CALL: "مكالمة",
  APP: "تطبيق",
  WHATSAPP: "واتساب",
  MESSENGER: "ماسنجر",
  MEDIA: "فيديو",
};

const TABS = [
  { value: "ALL", label: "الكل" },
  { value: "SEARCH_BROWSER", label: "بحث وتصفح" },
  { value: "CALL", label: "مكالمات" },
  { value: "APP", label: "تطبيقات" },
  { value: "WHATSAPP", label: "واتساب" },
  { value: "FACEBOOK", label: "فيسبوك" },
  { value: "MESSENGER", label: "ماسنجر" },
  { value: "MEDIA", label: "فيديوهات" },
];

const GROUP_TYPES: Record<string, string> = {
  WHATSAPP: "واتساب",
  MESSENGER: "ماسنجر",
  FACEBOOK: "فيسبوك",
  CALL: "مكالمات",
  APP: "تطبيقات",
  MEDIA: "فيديوهات ومحتوى",
  SEARCH_BROWSER: "بحث وتصفح",
};

const AVATAR_STYLES: Record<string, string> = {
  WHATSAPP: "bg-emerald-100 text-emerald-700",
  MESSENGER: "bg-blue-100 text-blue-700",
  CALL: "bg-rose-100 text-rose-700",
  APP: "bg-violet-100 text-violet-700",
  MEDIA: "bg-fuchsia-100 text-fuchsia-700",
  SEARCH_BROWSER: "bg-sky-100 text-sky-700",
};

const ICON_STYLES: Record<string, string> = {
  SEARCH: "bg-amber-100 text-amber-700",
  BROWSER: "bg-sky-100 text-sky-700",
  CALL: "bg-rose-100 text-rose-700",
  APP: "bg-violet-100 text-violet-700",
  WHATSAPP: "bg-emerald-100 text-emerald-700",
  MESSENGER: "bg-blue-100 text-blue-700",
  MEDIA: "bg-fuchsia-100 text-fuchsia-700",
};

const TYPE_PRIORITY = ["WHATSAPP", "MESSENGER", "CALL", "APP", "MEDIA", "SEARCH_BROWSER", "SEARCH", "BROWSER"];
function whatsMeta(meta: string | null): { text?: string; sender?: string; group?: boolean } {
  if (!meta) return {};
  try {
    let parsed: unknown = JSON.parse(meta);
    if (typeof parsed === "string") parsed = JSON.parse(parsed);
    const o = parsed as Record<string, unknown>;
    return {
      text: typeof o.text === "string" ? o.text : undefined,
      sender: typeof o.sender === "string" ? o.sender : undefined,
      group: o.group === true,
    };
  } catch {
    return {};
  }
}

function callMetaName(meta: string | null): string {
  if (!meta) return "";
  try {
    let parsed: unknown = JSON.parse(meta);
    if (typeof parsed === "string") parsed = JSON.parse(parsed);
    const o = parsed as Record<string, unknown>;
    return typeof o.name === "string" ? o.name : "";
  } catch {
    return "";
  }
}

function domainOf(url: string | null): string {
  if (!url) return "";
  try {
    return new URL(url).host.replace(/^www\./, "");
  } catch {
    return "";
  }
}

function identityOf(label: string): string {
  const l = label.trim().toLowerCase();
  const digits = l.match(/\d{7,}/);
  return digits ? digits[0] : l;
}

function detailText(ev: EventRow): string {
  if (ev.type === "CALL") {
    const dir =
      ev.direction === "INCOMING" ? "مكالمة واردة" : ev.direction === "MISSED" ? "مكالمة فائتة" : "مكالمة صادرة";
    const dur = ev.durationSec != null && ev.durationSec > 0 ? ` (${formatDuration(ev.durationSec)})` : "";
    const ph = ev.phone ? ` · ${ev.phone}` : "";
    return `${dir}${dur}${ph}`;
  }
  if (ev.type === "WHATSAPP" || ev.type === "MESSENGER") {
    const m = whatsMeta(ev.meta);
    const body = m.text ?? "";
    if (!body) return "بدون نص محفوظ";
    if (m.group && m.sender && ev.title && m.sender !== ev.title) return `${m.sender}: ${body}`;
    return body;
  }
  if (ev.type === "MEDIA") return ev.app ? `مشاهدة — ${ev.app}` : "مشاهدة";
  if (ev.type === "SEARCH") {
    const queryTxt = ev.title ? `"${ev.title}" — ` : "";
    return `${queryTxt}${ev.app ? `بحث في ${ev.app}` : "بحث"}`;
  }
  return ev.url ? prettyUrl(ev.url) : ev.packageName ?? ev.app ?? "";
}
function groupOf(ev: EventRow): { key: string; type: string; label: string; phone?: string } {
  switch (ev.type) {
    case "WHATSAPP":
      return {
        key: `WA|${ev.deviceId}|${ev.title ?? "غير معروف"}`,
        type: "WHATSAPP",
        label: ev.title || "غير معروف",
      };
    case "MESSENGER":
      return {
        key: `MES|${ev.deviceId}|${ev.title ?? "غير معروف"}`,
        type: "MESSENGER",
        label: ev.title || "غير معروف",
      };
    case "MEDIA":
      return {
        key: `MEDIA|${ev.deviceId}|${ev.title ?? "غير معروف"}`,
        type: "MEDIA",
        label: ev.title || "محتوى غير معروف",
      };
    case "CALL": {
      const name = callMetaName(ev.meta) || ev.title || "";
      const label = name || ev.phone || "رقم غير معروف";
      return { key: `CALL|${ev.deviceId}|${label}`, type: "CALL", label, phone: ev.phone ?? undefined };
    }
    case "APP":
      return {
        key: `APP|${ev.deviceId}|${ev.packageName || ev.app || "?"}`,
        type: "APP",
        label: ev.app || ev.packageName || "تطبيق",
      };
    case "SEARCH":
    case "BROWSER": {
      const d = domainOf(ev.url);
      if (ev.type === "SEARCH" && !d) {
        return { key: `WEB|${ev.deviceId}|searches`, type: "SEARCH_BROWSER", label: "عمليات البحث" };
      }
      return {
        key: `WEB|${ev.deviceId}|${d || "web"}`,
        type: "SEARCH_BROWSER",
        label: d || ev.title || "موقع",
      };
    }
    default:
      return { key: `${ev.type}|${ev.deviceId}`, type: ev.type, label: ev.title ?? "حدث" };
  }
}

interface EventGroup {
  key: string;
  type: string;
  label: string;
  phone?: string;
  types: string[];
  domainGroup: boolean;
  events: EventRow[];
}

function DirectionIcon({ ev }: { ev: EventRow }) {
  if (ev.direction === "MISSED") return <PhoneMissed className="w-3.5 h-3.5 text-rose-500 shrink-0" />;
  if (ev.direction === "OUTGOING") return <ArrowUpRight className="w-3.5 h-3.5 text-sky-500 shrink-0" />;
  if (ev.direction === "INCOMING") return <ArrowDownLeft className="w-3.5 h-3.5 text-emerald-500 shrink-0" />;
  return null;
}

function DirectionBadge({ ev }: { ev: EventRow }) {
  if (!ev.direction) return null;
  const label = ev.direction === "INCOMING" ? "واردة" : ev.direction === "MISSED" ? "فائتة" : "صادرة";
  const cls =
    ev.direction === "INCOMING"
      ? "bg-emerald-50 text-emerald-700"
      : ev.direction === "MISSED"
        ? "bg-rose-50 text-rose-700"
        : "bg-sky-50 text-sky-700";
  return (
    <Badge variant="secondary" className={cn("text-[10px] shrink-0 gap-0.5", cls)}>
      <DirectionIcon ev={ev} />
      {label}
    </Badge>
  );
}

function EventIcon({ ev }: { ev: EventRow }) {
  if (ev.type === "CALL") return <Phone className="w-4 h-4" />;
  if (ev.type === "APP") return <Grid3X3 className="w-4 h-4" />;
  if (ev.type === "WHATSAPP") return <MessageCircle className="w-4 h-4" />;
  if (ev.type === "MESSENGER") return <Send className="w-4 h-4" />;
  if (ev.type === "MEDIA") return <Video className="w-4 h-4" />;
  if (ev.type === "SEARCH") return <Search className="w-4 h-4" />;
  return <Globe className="w-4 h-4" />;
}
function ThreadItem({ ev, groupLabel }: { ev: EventRow; groupLabel: string }) {
  const whats = ev.type === "WHATSAPP" || ev.type === "MESSENGER" ? whatsMeta(ev.meta) : null;
  const isWeb = ev.type === "SEARCH" || ev.type === "BROWSER";
  const isMsg = ev.type === "WHATSAPP" || ev.type === "MESSENGER";
  const out = ev.direction === "OUTGOING";

  return (
    <div
      className={cn(
        "flex w-full",
        isMsg ? (out ? "justify-start" : "justify-end") : "justify-start"
      )}
    >
      <div
        onClick={isMsg ? () => openDetailsHandler?.(ev) : undefined}
        title={isMsg ? "اضغط لعرض تفاصيل الرسالة كاملة" : undefined}
        className={cn(
          "rounded-xl px-3.5 py-2.5 text-right border shadow-xs",
          isMsg ? "max-w-[85%] sm:max-w-[75%]" : "w-full",
          isMsg
            ? out
              ? "bg-emerald-50/90 border-emerald-200 rounded-tr-xs"
              : "bg-white border-slate-200 rounded-tl-xs"
            : "bg-white border-slate-100",
          isMsg && "cursor-pointer hover:ring-1 hover:ring-emerald-300 transition-shadow"
        )}
      >
        <div className="flex items-center gap-2 flex-wrap">
          {ev.type === "WHATSAPP" ? (
            <Badge variant="secondary" className="text-[10px] bg-emerald-100/70 text-emerald-800 shrink-0">
              واتساب
            </Badge>
          ) : ev.type === "MESSENGER" ? (
            <Badge variant="secondary" className="text-[10px] bg-blue-50 text-blue-700 shrink-0">
              ماسنجر
            </Badge>
          ) : ev.type === "MEDIA" ? (
            <Badge variant="secondary" className="text-[10px] bg-fuchsia-50 text-fuchsia-700 shrink-0">
              <Video className="w-3 h-3" /> فيديو
            </Badge>
          ) : ev.type === "CALL" ? (
            <Badge variant="secondary" className="text-[10px] bg-rose-50 text-rose-700 shrink-0">
              <Phone className="w-3 h-3" /> مكالمة
            </Badge>
          ) : ev.type === "SEARCH" ? (
            <Badge variant="secondary" className="text-[10px] bg-amber-50 text-amber-700 shrink-0">
              <Search className="w-3 h-3" /> بحث
            </Badge>
          ) : null}
          <DirectionBadge ev={ev} />
          {whats?.group && (
            <Badge variant="secondary" className="text-[10px] bg-emerald-50 text-emerald-700 shrink-0">
              مجموعة
            </Badge>
          )}
          {whats?.group && whats.sender && (
            <span className="text-[11px] font-medium text-slate-600 shrink-0">{whats.sender}</span>
          )}
          {ev.type === "CALL" && ev.phone && (
            <span className="text-[11px] font-medium text-slate-600 shrink-0" dir="ltr">
              {ev.phone}
            </span>
          )}
          {ev.incognito && (
            <Badge className="text-[10px] bg-slate-800 text-white gap-1 shrink-0">
              <EyeOff className="w-3 h-3" /> وضع خفي
            </Badge>
          )}
          {ev.type === "CALL" && ev.durationSec != null && ev.durationSec > 0 && (
            <span className="text-[11px] text-slate-500">{formatDuration(ev.durationSec)}</span>
          )}
          {ev.type === "MEDIA" && ev.app && ev.app !== groupLabel && (
            <span className="text-[11px] text-slate-500 shrink-0">{ev.app}</span>
          )}
          <span className="text-[10px] text-slate-400 mr-auto shrink-0">
            {formatDateTime(ev.occurredAt)} · {formatClock(ev.occurredAt)}
          </span>
          <button
            onClick={(e) => deleteSingle(ev, e)}
            className="text-slate-300 hover:text-red-500 transition-colors shrink-0"
            title="حذف هذا الحدث"
          >
            <Trash2 className="w-3.5 h-3.5" />
          </button>
        </div>

        {isWeb && ev.url ? (
          <a
            href={ev.url}
            target="_blank"
            rel="noreferrer"
            title={ev.url}
            dir="auto"
            onClick={(e) => e.stopPropagation()}
            className="text-xs text-sky-600 hover:text-sky-700 hover:underline mt-1.5 inline-block cursor-pointer"
          >
            {ev.type === "SEARCH" && ev.title ? `${ev.title} — ` : ""}
            {prettyUrl(ev.url)}
          </a>
        ) : ev.type === "SEARCH" && !ev.url ? (
          <div className="mt-1.5" dir="auto">
            <p className="text-sm font-semibold text-slate-800">{ev.title || "بحث بدون نص"}</p>
            {ev.app && <p className="text-[11px] text-slate-400 mt-0.5">عبر {ev.app}</p>}
          </div>
        ) : (
          <p className="text-xs sm:text-sm text-slate-800 mt-1.5 whitespace-pre-wrap break-words leading-relaxed" dir="auto">
            {isMsg
              ? (whats?.text ?? "—")
              : ev.type === "APP"
                ? `${ev.app ?? ev.packageName ?? ""} — تم فتح التطبيق`
                : detailText(ev)}
          </p>
        )}
      </div>
    </div>
  );
}
let deleteSingleHandler: ((ev: EventRow, e: { stopPropagation: () => void }) => void) | null = null;
function deleteSingle(ev: EventRow, e: { stopPropagation: () => void }) {
  e.stopPropagation();
  deleteSingleHandler?.(ev, e);
}

let openDetailsHandler: ((ev: EventRow) => void) | null = null;

function ThreadPanel({ group }: { group: EventGroup }) {
  const [shown, setShown] = useState(50);
  const isChatGroup = group.types.includes("WHATSAPP") || group.types.includes("MESSENGER");

  const items = useMemo(() => {
    const slice = group.events.slice(0, shown);
    return isChatGroup ? [...slice].reverse() : slice;
  }, [group.events, shown, isChatGroup]);

  return (
    <div className="mx-3 mb-3 rounded-xl border border-slate-200 bg-slate-100/70 px-3 py-3 space-y-2">
      <div className="text-[11px] text-slate-500 flex items-center justify-between px-1 pb-1 border-b border-slate-200/60">
        <span>
          {group.events.length} حدث — {isChatGroup ? "مرتبة كمحادثة (يمين: صادرة | يسار: واردة)" : "مرتبة من الأحدث للأقدم"}
        </span>
      </div>
      {group.events.length > shown && isChatGroup && (
        <Button variant="outline" size="sm" className="w-full h-8 text-xs bg-white" onClick={() => setShown(shown + 50)}>
          تحميل رسائل أقدم ({group.events.length - shown} متبقي)
        </Button>
      )}
      <div className="space-y-2">
        {items.map((ev) => (
          <ThreadItem key={ev.id} ev={ev} groupLabel={group.label} />
        ))}
      </div>
      {group.events.length > shown && !isChatGroup && (
        <Button variant="outline" size="sm" className="w-full h-8 text-xs bg-white" onClick={() => setShown(shown + 50)}>
          عرض أقدم ({group.events.length - shown} حدث متبقي)
        </Button>
      )}
    </div>
  );
}

function MessageDetailsDialog({ ev, onClose }: { ev: EventRow | null; onClose: () => void }) {
  const [copied, setCopied] = useState(false);
  if (!ev) return null;
  const whats = whatsMeta(ev.meta);
  const text = whats.text ?? "";
  const oldRecord = !text;

  async function copyText() {
    try {
      await navigator.clipboard.writeText(text);
      setCopied(true);
      setTimeout(() => setCopied(false), 1500);
    } catch {}
  }

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent dir="rtl" className="max-w-lg">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2 flex-wrap" dir="auto">
            {ev.type === "WHATSAPP" ? "واتساب — " : "ماسنجر — "}
            {ev.title || "محادثة غير محددة"}
          </DialogTitle>
          <DialogDescription>التفاصيل الكاملة للرسالة كما وصلت من الجهاز الفرعي</DialogDescription>
        </DialogHeader>
        <div className="space-y-3">
          <div className="flex items-center gap-2 flex-wrap">
            <DirectionBadge ev={ev} />
            {whats.group && (
              <Badge variant="secondary" className="text-[10px] bg-emerald-50 text-emerald-700">
                مجموعة
              </Badge>
            )}
            {whats.group && whats.sender && (
              <span className="text-xs text-slate-600" dir="auto">
                من: {whats.sender}
              </span>
            )}
            {ev.app && (
              <Badge variant="secondary" className="text-[10px] bg-slate-100 text-slate-600">
                {ev.app}
              </Badge>
            )}
          </div>
          <div
            className="rounded-lg border border-slate-200 bg-slate-50 px-3 py-3 text-sm whitespace-pre-wrap break-words max-h-64 overflow-y-auto"
            dir="auto"
          >
            {oldRecord ? "بدون نص محفوظ" : text}
          </div>
          <div className="text-[11px] text-slate-500 space-y-0.5">
            <p>الجهاز: {ev.device.name}</p>
            <p>
              الوقت: {formatDateTime(ev.occurredAt)} — {formatClock(ev.occurredAt)}
            </p>
          </div>
        </div>
        <div className="flex gap-2">
          <Button variant="outline" size="sm" onClick={copyText} disabled={oldRecord} className="gap-1 text-xs">
            {copied ? <Check className="w-3.5 h-3.5 text-emerald-600" /> : <Copy className="w-3.5 h-3.5" />}
            {copied ? "تم النسخ ✓" : "نسخ النص"}
          </Button>
        </div>
      </DialogContent>
    </Dialog>
  );
}
function GroupRow({
  group,
  expanded,
  onToggle,
  onDelete,
}: {
  group: EventGroup;
  expanded: boolean;
  onToggle: () => void;
  onDelete: () => void;
}) {
  const last = group.events[0];
  const letter = group.label.trim().charAt(0) || "؟";

  return (
    <div>
      <div
        onClick={onToggle}
        className="px-4 py-3 flex items-center gap-3 hover:bg-slate-50/70 cursor-pointer transition-colors"
      >
        <div
          className={cn(
            "w-10 h-10 rounded-full flex items-center justify-center shrink-0 font-bold text-base",
            AVATAR_STYLES[group.type] ?? "bg-slate-100 text-slate-600"
          )}
        >
          {group.type === "SEARCH_BROWSER" ? <Globe className="w-5 h-5" /> : group.type === "CALL" ? <Phone className="w-5 h-5" /> : letter}
        </div>
        <div className="flex-1 min-w-0">
          <div className="flex items-center gap-2 flex-wrap">
            <span className="text-sm font-semibold text-slate-800 break-all" dir="auto">
              {group.label}
            </span>
            {group.phone && group.phone !== group.label && (
              <span className="text-[11px] text-slate-400 break-all" dir="ltr">
                {group.phone}
              </span>
            )}
            <Badge variant="secondary" className="text-[10px] bg-slate-100 text-slate-600 shrink-0">
              {group.events.length} {group.events.length === 1 ? "حدث" : "أحداث"}
            </Badge>
            {group.types.map((t) => (
              <Badge
                key={t}
                variant="secondary"
                className="text-[10px] bg-white text-slate-500 border shrink-0"
              >
                {GROUP_TYPES[t] ?? TYPE_LABELS[t] ?? t}
              </Badge>
            ))}
          </div>
          <p className="text-xs text-slate-500 truncate mt-0.5 flex items-center gap-1" dir="auto" title={detailText(last) || undefined}>
            <DirectionIcon ev={last} /> <span>{detailText(last) || "—"}</span>
          </p>
          <p className="text-[11px] text-slate-400 mt-0.5">
            {last.device.name} · {timeAgo(last.occurredAt)}
          </p>
        </div>
        <button
          onClick={(e) => {
            e.stopPropagation();
            onDelete();
          }}
          className="text-slate-300 hover:text-red-500 transition-colors shrink-0 p-1"
          title="حذف هذا المجلد وكل محتواه"
        >
          <Trash2 className="w-4 h-4" />
        </button>
        <ChevronDown
          className={cn("w-4 h-4 text-slate-400 shrink-0 transition-transform", expanded && "rotate-180")}
        />
      </div>
      {expanded && <ThreadPanel group={group} />}
    </div>
  );
}

function FlatRow({ ev }: { ev: EventRow }) {
  const whats = ev.type === "WHATSAPP" || ev.type === "MESSENGER" ? whatsMeta(ev.meta) : null;
  const isWeb = ev.type === "SEARCH" || ev.type === "BROWSER";
  return (
    <div className="px-4 py-3 flex items-start gap-3 hover:bg-slate-50/70 transition-colors">
      <div className={cn("w-9 h-9 rounded-lg flex items-center justify-center shrink-0 mt-0.5", ICON_STYLES[ev.type])}>
        <EventIcon ev={ev} />
      </div>
      <div className="flex-1 min-w-0">
        <div className="flex items-center gap-2 flex-wrap">
          <span className="text-sm font-medium text-slate-800 break-all" title={ev.title ?? undefined}>
            {ev.type === "CALL"
              ? `${callMetaName(ev.meta) || ev.title ? `${callMetaName(ev.meta) || ev.title} — ` : ""}${ev.phone ?? "رقم غير معروف"}`
              : ev.title ?? prettyUrl(ev.url ?? "") ?? "—"}
          </span>
          <Badge variant="secondary" className="text-[10px] bg-slate-100 text-slate-600 shrink-0">
            {TYPE_LABELS[ev.type] ?? ev.type}
          </Badge>
          <DirectionBadge ev={ev} />
          {whats?.group && (
            <Badge variant="secondary" className="text-[10px] bg-emerald-50 text-emerald-700 shrink-0">
              مجموعة
            </Badge>
          )}
          {ev.incognito && (
            <Badge className="text-[10px] bg-slate-800 text-white gap-1 shrink-0">
              <EyeOff className="w-3 h-3" /> وضع خفي
            </Badge>
          )}
          {ev.type === "CALL" && ev.durationSec != null && ev.durationSec > 0 && (
            <span className="text-[11px] text-slate-500">{formatDuration(ev.durationSec)}</span>
          )}
        </div>

        {isWeb && ev.url ? (
          <a
            href={ev.url}
            target="_blank"
            rel="noreferrer"
            title={ev.url}
            dir="auto"
            onClick={(e) => e.stopPropagation()}
            className="text-xs text-sky-600 hover:text-sky-700 hover:underline truncate mt-1 block cursor-pointer"
          >
            {prettyUrl(ev.url)}
          </a>
        ) : (
          <p className="text-xs text-slate-500 truncate mt-1" dir="auto" title={detailText(ev) || undefined}>
            {detailText(ev)}
          </p>
        )}

        <p className="text-[11px] text-slate-400 mt-0.5">
          {ev.device.name} · {formatDateTime(ev.occurredAt)} · {formatClock(ev.occurredAt)}
          {ev.app ? ` · ${ev.app}` : ""}
        </p>
      </div>
    </div>
  );
}
export function EventsFeed({
  events,
  devices,
  typeFilter,
  onTypeFilter,
  query,
  onQuery,
  live,
  onLive,
  loading,
  onRefresh,
  onLoadMore,
  hasMore,
  total,
  dateFrom,
  dateTo,
  onDateFrom,
  onDateTo,
  onHoverChange,
}: {
  events: EventRow[];
  devices: DeviceInfo[];
  typeFilter: string;
  onTypeFilter: (t: string) => void;
  query: string;
  onQuery: (q: string) => void;
  live: boolean;
  onLive: (v: boolean) => void;
  loading: boolean;
  onRefresh: () => void;
  onLoadMore: () => void;
  hasMore: boolean;
  total: number;
  dateFrom: string;
  dateTo: string;
  onDateFrom: (value: string) => void;
  onDateTo: (value: string) => void;
  onHoverChange?: (hovering: boolean) => void;
}) {
  const [mode, setMode] = useState<"grouped" | "flat">("grouped");
  const [expanded, setExpanded] = useState<Set<string>>(new Set());
  const [confirmDel, setConfirmDel] = useState<
    | { kind: "shown" }
    | { kind: "group"; group: EventGroup }
    | { kind: "item"; ev: EventRow }
    | null
  >(null);
  const [deleting, setDeleting] = useState(false);
  const [detailsEv, setDetailsEv] = useState<EventRow | null>(null);

  const groups = useMemo(() => {
    const map = new Map<string, EventGroup>();
    for (const ev of events) {
      const g = groupOf(ev);
      let grp = map.get(g.key);
      if (!grp) {
        grp = { key: g.key, type: g.type, label: g.label, phone: g.phone, types: [g.type], domainGroup: false, events: [] };
        map.set(g.key, grp);
      }
      grp.events.push(ev);
    }
    const identity = new Map<string, EventGroup>();
    const merged: EventGroup[] = [];
    for (const grp of map.values()) {
      if (!grp.domainGroup && grp.type === "SEARCH_BROWSER" && domainOf(grp.events[0]?.url ?? null)) {
        grp.domainGroup = true;
      }
      const idKey = `${grp.events[0].deviceId}|${identityOf(grp.label)}`;
      const existing = identity.get(idKey);
      if (existing && existing !== grp) {
        existing.events.push(...grp.events);
        for (const t of grp.types) if (!existing.types.includes(t)) existing.types.push(t);
        if (!existing.phone && grp.phone) existing.phone = grp.phone;
        existing.events.sort(
          (a, b) => new Date(b.occurredAt).getTime() - new Date(a.occurredAt).getTime()
        );
        existing.type = TYPE_PRIORITY.find((t) => existing.types.includes(t)) ?? existing.type;
      } else if (!existing) {
        identity.set(idKey, grp);
        merged.push(grp);
      }
    }
    for (const g of merged) {
      g.events.sort((a, b) => new Date(b.occurredAt).getTime() - new Date(a.occurredAt).getTime());
    }
    merged.sort(
      (a, b) => new Date(b.events[0].occurredAt).getTime() - new Date(a.events[0].occurredAt).getTime()
    );
    return merged;
  }, [events]);

  function toggleGroup(key: string) {
    setExpanded((prev) => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  }

  function groupDeletePayload(group: EventGroup): { ids: string[]; targets: Record<string, unknown>[] } {
    const ids = group.events.map((e) => e.id);
    const dev = group.events[0].deviceId;
    const types = group.types;
    const targets: Record<string, unknown>[] = [];
    const numeric = group.label.match(/\d{7,}/)?.[0];
    if (types.includes("WHATSAPP")) targets.push({ deviceId: dev, type: "WHATSAPP", title: group.label });
    if (types.includes("MESSENGER")) targets.push({ deviceId: dev, type: "MESSENGER", title: group.label });
    if (types.includes("MEDIA")) targets.push({ deviceId: dev, type: "MEDIA", title: group.label });
    if (types.includes("CALL") && numeric) targets.push({ deviceId: dev, type: "CALL", phone: group.label });
    if (types.includes("APP")) {
      targets.push({ deviceId: dev, type: "APP", app: group.label });
      for (const pkg of new Set(group.events.map((e) => e.packageName).filter(Boolean) as string[])) {
        targets.push({ deviceId: dev, type: "APP", packageName: pkg });
      }
    }
    if (group.domainGroup) {
      for (const t of ["SEARCH", "BROWSER"]) {
        targets.push({ deviceId: dev, type: t, urlPrefix: `https://${group.label}` });
        targets.push({ deviceId: dev, type: t, urlPrefix: `https://www.${group.label}` });
      }
    }
    return { ids, targets };
  }
  async function performDelete() {
    if (!confirmDel) return;
    setDeleting(true);
    try {
      let payload: Record<string, unknown> | null = null;
      if (confirmDel.kind === "item") {
        payload = { ids: [confirmDel.ev.id] };
      } else if (confirmDel.kind === "group") {
        payload = groupDeletePayload(confirmDel.group);
      } else {
        payload = { ids: events.map((event) => event.id) };
      }
      const res = await fetch("/api/admin/events", {
        method: "DELETE",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      });
      if (res.ok) {
        setConfirmDel(null);
        onRefresh();
      }
    } finally {
      setDeleting(false);
    }
  }

  deleteSingleHandler = (ev, _e) => setConfirmDel({ kind: "item", ev });
  openDetailsHandler = (ev) => setDetailsEv(ev);

  const confirmText = (() => {
    if (!confirmDel) return { title: "", desc: "" };
    if (confirmDel.kind === "item") {
      return { title: "حذف هذا الحدث؟", desc: "سيُحذف السجل نهائيًا ولا يمكن التراجع." };
    }
    if (confirmDel.kind === "group") {
      return {
        title: `حذف مجلد «${confirmDel.group.label}»؟`,
        desc: `سيُحذف كل محتوى هذا المجلد (${confirmDel.group.events.length} حدث معروض + أي أحداث أقدم لنفس الشخص/الموقع) نهائيًا.`,
      };
    }
    const scope =
      typeFilter === "ALL" ? "كل الأنواع" : GROUP_TYPES[typeFilter] ?? TYPE_LABELS[typeFilter] ?? typeFilter;
    return {
      title: "حذف السجلات المعروضة؟",
      desc: `سيُحذف ${events.length} سجلًا محمّلًا ومطابقًا للتبويب والفلاتر الحالية (${scope}). لا يمكن التراجع.`,
    };
  })();

  return (
    <div className="rounded-xl border border-slate-200 bg-white overflow-hidden flex flex-col">
      <div className="px-4 pt-3 border-b border-slate-100 space-y-3">
        <div className="flex items-center justify-between gap-2 flex-wrap">
          <div className="flex items-center gap-2">
            <Tabs value={typeFilter} onValueChange={onTypeFilter}>
              <TabsList className="h-8 bg-slate-100">
                {TABS.map((t) => (
                  <TabsTrigger key={t.value} value={t.value} className="text-xs h-7 px-3">
                    {t.label}
                  </TabsTrigger>
                ))}
              </TabsList>
            </Tabs>
          </div>
          <div className="flex items-center gap-3">
            <div className="flex items-center rounded-lg border border-slate-200 overflow-hidden">
              <button
                onClick={() => setMode("grouped")}
                className={cn(
                  "h-8 px-2.5 flex items-center gap-1 text-xs transition-colors",
                  mode === "grouped" ? "bg-emerald-600 text-white" : "bg-white text-slate-600 hover:bg-slate-50"
                )}
                title="عرض مجمّع: مجلد لكل شخص"
              >
                <MessagesSquare className="w-3.5 h-3.5" />
                مجمّع
              </button>
              <button
                onClick={() => setMode("flat")}
                className={cn(
                  "h-8 px-2.5 flex items-center gap-1 text-xs transition-colors",
                  mode === "flat" ? "bg-emerald-600 text-white" : "bg-white text-slate-600 hover:bg-slate-50"
                )}
                title="عرض القائمة المباشرة"
              >
                <List className="w-3.5 h-3.5" />
                قائمة
              </button>
            </div>
            <div className="flex items-center gap-2">
              <Switch id="live" checked={live} onCheckedChange={onLive} />
              <Label htmlFor="live" className="text-xs text-slate-600 flex items-center gap-1 cursor-pointer">
                <span className={cn("w-2 h-2 rounded-full", live ? "bg-emerald-500 animate-pulse" : "bg-slate-300")} />
                تحديث مباشر
              </Label>
            </div>
            <Button variant="outline" size="sm" onClick={onRefresh} className="h-8 gap-1 text-xs">
              {loading ? <Loader2 className="w-3.5 h-3.5 animate-spin" /> : <RefreshCw className="w-3.5 h-3.5" />}
              تحديث
            </Button>
            <Button
              variant="outline"
              size="sm"
              onClick={() => setConfirmDel({ kind: "shown" })}
              className="h-8 gap-1 text-xs text-red-600 hover:text-red-700 hover:bg-red-50"
            >
              <Trash2 className="w-3.5 h-3.5" />
              حذف
            </Button>
          </div>
        </div>
        <div className="pb-3 grid grid-cols-1 sm:grid-cols-[1fr_auto_auto_auto] gap-2 items-center">
          <div className="relative">
            <Search className="absolute right-3 top-2.5 w-4 h-4 text-slate-400" />
            <Input
              value={query}
              onChange={(e) => onQuery(e.target.value)}
              placeholder="ابحث في السجلات: كلمات البحث، المواقع، أرقام الهواتف، رسائل واتساب..."
              className="pr-9 h-9 text-sm bg-slate-50"
            />
          </div>
          <select
            aria-label="الفترة الزمنية"
            defaultValue="custom"
            onChange={(e) => {
              const value = e.target.value;
              const end = new Date();
              const start = new Date();
              const fmt = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
              if (value === "all") { onDateFrom(""); onDateTo(""); }
              else if (value === "today") { onDateFrom(fmt(start)); onDateTo(fmt(end)); }
              else if (value === "yesterday") { start.setDate(start.getDate() - 1); onDateFrom(fmt(start)); onDateTo(fmt(start)); }
              else if (value === "7") { start.setDate(start.getDate() - 6); onDateFrom(fmt(start)); onDateTo(fmt(end)); }
              else if (value === "30") { start.setDate(start.getDate() - 29); onDateFrom(fmt(start)); onDateTo(fmt(end)); }
            }}
            className="h-9 rounded-md border border-slate-200 bg-white px-2 text-xs text-slate-700"
          >
            <option value="custom">فترة مخصصة</option>
            <option value="all">كل التواريخ</option>
            <option value="today">اليوم</option>
            <option value="yesterday">أمس</option>
            <option value="7">آخر 7 أيام</option>
            <option value="30">آخر 30 يومًا</option>
          </select>
          <label className="flex items-center gap-2 text-xs text-slate-500 whitespace-nowrap">
            من <input aria-label="من تاريخ" type="date" value={dateFrom} max={dateTo || undefined} onChange={(e) => onDateFrom(e.target.value)} className="h-9 rounded-md border border-slate-200 px-2 text-slate-700" />
          </label>
          <label className="flex items-center gap-2 text-xs text-slate-500 whitespace-nowrap">
            إلى <input aria-label="إلى تاريخ" type="date" value={dateTo} min={dateFrom || undefined} onChange={(e) => onDateTo(e.target.value)} className="h-9 rounded-md border border-slate-200 px-2 text-slate-700" />
          </label>
        </div>
      </div>

      <div
        onMouseEnter={() => onHoverChange?.(true)}
        onMouseLeave={() => onHoverChange?.(false)}
      >
        <ScrollArea className="h-[65vh] min-h-[320px] max-h-[900px]">
          {events.length === 0 ? (
            <div className="p-10 text-center text-sm text-slate-500">
              لا توجد سجلات مطابقة — عند نشاط أي جهاز فرعي ستظهر الأحداث هنا فورًا.
            </div>
          ) : mode === "grouped" ? (
            <div className="divide-y divide-slate-100">
              {groups.map((g) => (
                <GroupRow
                  key={g.key}
                  group={g}
                  expanded={expanded.has(g.key)}
                  onToggle={() => toggleGroup(g.key)}
                  onDelete={() => setConfirmDel({ kind: "group", group: g })}
                />
              ))}
            </div>
          ) : (
            <div className="divide-y divide-slate-100">
              {events.map((ev) => (
                <FlatRow key={ev.id} ev={ev} />
              ))}
            </div>
          )}
        </ScrollArea>
        {hasMore && (
          <div className="border-t border-slate-100 p-3 text-center">
            <Button variant="outline" size="sm" onClick={onLoadMore} disabled={loading} className="min-w-36">
              {loading ? <Loader2 className="w-4 h-4 ml-2 animate-spin" /> : null}
              تحميل سجلات أقدم
            </Button>
          </div>
        )}
      </div>
      {events.length > 0 && (
        <div className="px-4 py-2 border-t border-slate-100 text-[11px] text-slate-400">
          {mode === "grouped"
            ? `${events.length} حدث مجمّعة في ${groups.length} مجلد.`
            : `تم تحميل ${events.length} من إجمالي ${total} سجل مطابق للفلاتر الحالية.`}
        </div>
      )}

      <AlertDialog open={confirmDel !== null} onOpenChange={(o) => !o && setConfirmDel(null)}>
        <AlertDialogContent dir="rtl">
          <AlertDialogHeader>
            <AlertDialogTitle>{confirmText.title}</AlertDialogTitle>
            <AlertDialogDescription>{confirmText.desc}</AlertDialogDescription>
          </AlertDialogHeader>
          <AlertDialogFooter className="gap-2">
            <AlertDialogCancel disabled={deleting}>إلغاء</AlertDialogCancel>
            <AlertDialogAction
              onClick={(e) => {
                e.preventDefault();
                performDelete();
              }}
              className="bg-red-600 hover:bg-red-500"
              disabled={deleting}
            >
              {deleting ? <Loader2 className="w-4 h-4 animate-spin" /> : <Trash2 className="w-4 h-4 ml-1" />}
              حذف نهائي
            </AlertDialogAction>
          </AlertDialogFooter>
        </AlertDialogContent>
      </AlertDialog>
              
    </div>
  );
}
