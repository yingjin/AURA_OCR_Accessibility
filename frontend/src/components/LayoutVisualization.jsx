import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import katex from 'katex';
import 'katex/dist/katex.min.css';
import { bboxPixelsFromAzurePolygon } from '../utils/ocrFontSizing.js';
import { FILE_SORT_OPTIONS, firstNonEmptyString, getOriginalPdfUrlForMathpixStyleJson, getOriginalPdfUrlForAzureLayoutJson, sortFileEntries } from '../utils/viewerUtils.js';
import { MathpixJsonViewer } from './MathpixJsonViewer.jsx';

/** Strip common LaTeX delimiters so KaTeX receives plain math. */
function stripFormulaDelimiters(s) {
  let t = String(s).trim();
  if (t.startsWith('$$') && t.endsWith('$$')) t = t.slice(2, -2).trim();
  else if (t.startsWith('\\(') && t.endsWith('\\)')) t = t.slice(2, -2).trim();
  else if (t.startsWith('\\[') && t.endsWith('\\]')) t = t.slice(2, -2).trim();
  else if (t.startsWith('$') && t.endsWith('$') && t.length > 1) t = t.slice(1, -1).trim();
  return t;
}

/**
 * Renders Azure formula text as typeset math (KaTeX), not raw LaTeX.
 * inlineFormula → inline math; formula / formulaBlock → display mode.
 */
function LayoutOverlayFormulaMath({ latex, category, fontSizePx, color }) {
  const displayMode = category !== 'inlineFormula';
  const html = useMemo(() => {
    const raw = stripFormulaDelimiters(latex);
    if (!raw) return null;
    try {
      return katex.renderToString(raw, {
        throwOnError: false,
        displayMode,
        output: 'html',
      });
    } catch {
      return null;
    }
  }, [latex, displayMode]);

  if (!html || html.includes('katex-error')) {
    return (
      <div
        className="layout-overlay-formula-text layout-overlay-formula-fallback"
        style={{
          fontSize: fontSizePx ? `${fontSizePx}px` : undefined,
          color,
        }}
      >
        {latex}
      </div>
    );
  }

  return (
    <div
      className="layout-overlay-formula-text layout-overlay-formula-katex"
      style={{
        fontSize: fontSizePx ? `${fontSizePx}px` : undefined,
        color,
      }}
      dangerouslySetInnerHTML={{ __html: html }}
    />
  );
}


// ── Layout Comparator word OCR (mirror project root main.html canvas logic) ──

/** @see /main.html — buildHwOffsetSet(jsonData.styles) */
function buildHwOffsetSet(styles) {
  const set = new Set();
  for (const style of styles || []) {
    if (!style.isHandwritten) continue;
    for (const span of style.spans || []) {
      for (let i = 0; i < span.length; i++) set.add(span.offset + i);
    }
  }
  return set;
}

function isAzureWordHandwritten(word, hwOffsets) {
  if (!hwOffsets || hwOffsets.size === 0) return false;
  const span = word.span || {};
  if (span.offset == null) return false;
  const len = span.length || 1;
  for (let i = 0; i < len; i++) {
    if (hwOffsets.has(span.offset + i)) return true;
  }
  return false;
}

/** main.html: fs = Math.max(6, Math.min(bh * 0.62, 13)) with bh in px */
function mainHtmlWordFontSizePx(bbHeightPx) {
  if (bbHeightPx == null || !Number.isFinite(bbHeightPx)) return 8;
  return Math.round(Math.max(6, Math.min(bbHeightPx * 0.62, 13)));
}

/** main.html inline formula: Math.max(6, Math.min(bh * 0.55, 11)) */
function layoutFormulaFontSizePx(bbHeightPx) {
  if (bbHeightPx == null || !Number.isFinite(bbHeightPx)) return 8;
  return Math.round(Math.max(6, Math.min(bbHeightPx * 0.55, 11)));
}

/** main.html word polygon colors (confidence bands + handwritten) */
function layoutComparatorWordRegionStyles(confidence, isHandwritten) {
  if (isHandwritten) {
    return {
      fill: 'rgba(236,72,153,0.15)',
      stroke: 'rgba(236,72,153,0.75)',
      borderWidthPx: 1.2,
      textColor: 'rgba(156,39,176,0.9)',
    };
  }
  const conf = confidence ?? 1;
  if (conf >= 0.8) {
    return {
      fill: 'rgba(59,91,219,0.12)',
      stroke: 'rgba(59,91,219,0.6)',
      borderWidthPx: 0.7,
      textColor: '#1a1a2e',
    };
  }
  if (conf >= 0.5) {
    return {
      fill: 'rgba(234,179,8,0.12)',
      stroke: 'rgba(234,179,8,0.55)',
      borderWidthPx: 0.7,
      textColor: '#1a1a2e',
    };
  }
  return {
    fill: 'rgba(224,49,49,0.14)',
    stroke: 'rgba(224,49,49,0.6)',
    borderWidthPx: 0.7,
    textColor: '#1a1a2e',
  };
}

/** Checkbox accent — matches main.html .swatch-word */
const LAYOUT_COMPARATOR_WORD_LEGEND = {
  accent: 'rgba(59, 91, 219, 0.85)',
  label: '#1a1a2e',
};

/** Human-readable name for legend and tooltips (no angle-bracket tags). */
function layoutCategoryDisplayName(category) {
  const c = String(category || 'unknown');
  const map = {
    paragraph: 'Paragraph',
    title: 'Title',
    sectionHeading: 'Section heading',
    sectionheading: 'Section heading',
    pageHeader: 'Page header',
    pageheader: 'Page header',
    pageFooter: 'Page footer',
    pagefooter: 'Page footer',
    footnote: 'Footnote',
    pageNumber: 'Page number',
    pagenumber: 'Page number',
    figure: 'Figure',
    table: 'Table',
    formula: 'Formula',
    formulaBlock: 'Formula block',
    inlineFormula: 'Inline formula',
    line: 'Line',
  };
  const lower = c.toLowerCase();
  if (map[c]) return map[c];
  if (map[lower]) return map[lower];
  return c
    .replace(/([a-z])([A-Z])/g, '$1 $2')
    .replace(/^./, (s) => s.toUpperCase());
}

/**
 * Distinct categorical colors (well-separated hues; colorblind-friendly base set).
 * Borders are saturated; fills are light tints; text is dark for contrast on pale fill.
 */
function layoutCategoryColors(category) {
  /* Hues spread ~32°+ apart; no two neighbors share the same family (blue/red/green/purple/orange/cyan/…) */
  const map = {
    paragraph: { border: '#377EB8', fill: 'rgba(55, 126, 184, 0.12)', text: '#1a3d5c' },
    title: { border: '#E41A1C', fill: 'rgba(228, 26, 28, 0.11)', text: '#8f0f11' },
    sectionHeading: { border: '#4DAF4A', fill: 'rgba(77, 175, 74, 0.12)', text: '#245522' },
    sectionheading: { border: '#4DAF4A', fill: 'rgba(77, 175, 74, 0.12)', text: '#245522' },
    pageHeader: { border: '#FF7F00', fill: 'rgba(255, 127, 0, 0.12)', text: '#994c00' },
    pageFooter: { border: '#332288', fill: 'rgba(51, 34, 136, 0.14)', text: '#1e1450' },
    footnote: { border: '#F781BF', fill: 'rgba(247, 129, 191, 0.15)', text: '#8f3d66' },
    pageNumber: { border: '#A65628', fill: 'rgba(166, 86, 40, 0.13)', text: '#5c3816' },
    figure: { border: '#984EA3', fill: 'rgba(152, 78, 163, 0.12)', text: '#4a2550' },
    table: { border: '#17BECF', fill: 'rgba(23, 190, 207, 0.12)', text: '#0d5c66' },
    formula: { border: '#BCBD22', fill: 'rgba(188, 189, 34, 0.16)', text: '#4d4e12' },
    /* main.html ROLE_STYLES.formulaBlock */
    formulaBlock: {
      border: 'rgba(217, 119, 6, 0.75)',
      fill: 'rgba(217, 119, 6, 0.10)',
      text: 'rgba(120, 53, 15, 0.95)',
    },
    /* main.html inline formula — teal */
    inlineFormula: {
      border: 'rgba(20, 184, 166, 0.85)',
      fill: 'rgba(20, 184, 166, 0.08)',
      text: 'rgba(15, 150, 130, 0.95)',
    },
    /* Magenta line vs green sectionHeading vs light-pink footnote */
    line: { border: '#C51B8A', fill: 'rgba(197, 27, 138, 0.11)', text: '#6b0f4a' },
  };
  const k = String(category || '');
  if (map[k]) return map[k];
  const lower = k.toLowerCase();
  if (map[lower]) return map[lower];
  // Golden-angle hue steps so arbitrary category names get maximally spread colors
  let h = 0;
  for (let i = 0; i < k.length; i += 1) h = (h * 31 + k.charCodeAt(i)) >>> 0;
  const hue = (h * 137.5080459) % 360;
  const sat = 72;
  const borderL = 42;
  const textL = 24;
  return {
    border: `hsl(${hue} ${sat}% ${borderL}%)`,
    fill: `hsla(${hue} ${Math.min(sat + 5, 85)}% 52% / 0.14)`,
    text: `hsl(${hue} ${sat - 8}% ${textL}%)`,
  };
}

function normalizeParagraphCategory(role) {
  if (role == null || role === '') return 'paragraph';
  return String(role);
}

function stripAzureInlinePlaceholders(text) {
  if (text == null) return text;
  // Azure prebuilt-layout paragraph content may include marker tokens such as ":formula:" or ":selected:".
  // We render formulas separately from `pages[].formulas`, so these tokens should not be shown as text.
  return String(text)
    .replace(/:formula:/g, '')
    .replace(/:selected:/g, '')
    .replace(/[ \t]+\n/g, '\n')
    .replace(/\n[ \t]+/g, '\n')
    .replace(/[ \t]{2,}/g, ' ')
    .trim();
}

/**
 * Collect overlay items from Azure Document Intelligence layout JSON (prebuilt-layout).
 * Uses paragraphs, figures, tables, formulas, and page lines so OCR text aligns with PDF regions.
 */
function collectAzureLayoutItems(analyzeResultRoot) {
  const ar = analyzeResultRoot && typeof analyzeResultRoot === 'object' ? analyzeResultRoot : null;
  if (!ar) return [];

  const items = [];
  let id = 0;
  const nextId = (prefix) => `${prefix}-${id++}`;

  const paragraphs = Array.isArray(ar.paragraphs) ? ar.paragraphs : [];
  paragraphs.forEach((p) => {
    const category = normalizeParagraphCategory(p?.role);
    const text = stripAzureInlinePlaceholders(firstNonEmptyString(p?.content, p?.text) || '');
    const regions = Array.isArray(p?.boundingRegions) ? p.boundingRegions : [];
    regions.forEach((br) => {
      const poly = br?.polygon;
      const pageNumber = br?.pageNumber ?? br?.page_number;
      if (!poly || pageNumber == null) return;
      items.push({
        id: nextId('p'),
        category,
        text,
        polygon: poly,
        pageNumber: Number(pageNumber),
        zIndex: 4,
      });
    });
  });

  const figures = Array.isArray(ar.figures) ? ar.figures : [];
  figures.forEach((f) => {
    const cap = f?.caption;
    let caption = '';
    if (typeof cap === 'string') caption = cap.trim();
    else if (cap && typeof cap === 'object') caption = firstNonEmptyString(cap.content, cap.text) || '';
    // Vision-model alt text is written in-place onto the same layout JSON (altText / extendedAltText).
    const altText = firstNonEmptyString(f?.altText, f?.extendedAltText) || '';
    const figureType = typeof f?.figureType === 'string' ? f.figureType.trim() : '';
    const text = altText || caption;
    const regions = Array.isArray(f?.boundingRegions) ? f.boundingRegions : [];
    regions.forEach((br) => {
      const poly = br?.polygon;
      const pageNumber = br?.pageNumber ?? br?.page_number;
      if (!poly || pageNumber == null) return;
      items.push({
        id: nextId('fig'),
        category: 'figure',
        text,
        altText: altText || undefined,
        caption: caption || undefined,
        figureType: figureType || undefined,
        polygon: poly,
        pageNumber: Number(pageNumber),
        zIndex: 5,
      });
    });
  });

  const tables = Array.isArray(ar.tables) ? ar.tables : [];
  tables.forEach((t) => {
    const regions = Array.isArray(t?.boundingRegions) ? t.boundingRegions : [];
    regions.forEach((br) => {
      const poly = br?.polygon;
      const pageNumber = br?.pageNumber ?? br?.page_number;
      if (!poly || pageNumber == null) return;
      items.push({
        id: nextId('tbl'),
        category: 'table',
        text: '',
        polygon: poly,
        pageNumber: Number(pageNumber),
        zIndex: 3,
      });
    });
  });

  const formulas = Array.isArray(ar.formulas) ? ar.formulas : [];
  formulas.forEach((f) => {
    const text = firstNonEmptyString(f?.content, f?.value, f?.text) || '';
    const regions = Array.isArray(f?.boundingRegions) ? f.boundingRegions : [];
    regions.forEach((br) => {
      const poly = br?.polygon;
      const pageNumber = br?.pageNumber ?? br?.page_number;
      if (!poly || pageNumber == null) return;
      items.push({
        id: nextId('fm'),
        category: 'formula',
        text,
        polygon: poly,
        pageNumber: Number(pageNumber),
        zIndex: 6,
      });
    });
  });

  /** Per-page inline / line formulas (Azure: pages[].formulas with polygon + value) — main.html section 4b */
  const pages = Array.isArray(ar.pages) ? ar.pages : [];
  pages.forEach((page, pidx) => {
    const pageNumber = Number(page?.pageNumber ?? page?.page_number ?? pidx + 1);
    const pageFormulas = Array.isArray(page?.formulas) ? page.formulas : [];
    pageFormulas.forEach((f) => {
      const poly = f?.polygon;
      if (!poly) return;
      const text = firstNonEmptyString(f?.value, f?.content, f?.text) || '';
      items.push({
        id: nextId('inf'),
        category: 'inlineFormula',
        text,
        polygon: poly,
        pageNumber,
        zIndex: 7,
      });
    });
  });

  return items;
}

/** Word-level OCR from Azure pages[].words — independent of layout tags; one box per word. */
function collectAzureWordItems(analyzeResultRoot) {
  const ar = analyzeResultRoot && typeof analyzeResultRoot === 'object' ? analyzeResultRoot : null;
  if (!ar) return [];
  const pages = Array.isArray(ar.pages) ? ar.pages : [];
  const out = [];
  let w = 0;
  pages.forEach((page, pidx) => {
    const pageNumber = Number(page?.pageNumber ?? page?.page_number ?? pidx + 1);
    const words = Array.isArray(page?.words) ? page.words : [];
    words.forEach((word) => {
      const poly = word?.polygon;
      if (!poly) return;
      const text = firstNonEmptyString(word?.content, word?.text) || '';
      const confidence = word?.confidence != null ? Number(word.confidence) : 1;
      out.push({
        id: `word-${w++}`,
        kind: 'word',
        text,
        polygon: poly,
        pageNumber,
        zIndex: 20,
        confidence: Number.isFinite(confidence) ? confidence : 1,
        span: word?.span && typeof word.span === 'object' ? word.span : undefined,
      });
    });
  });
  return out;
}

/** Measures canvas size for layout overlay (percent-based regions). */
function LayoutPageOverlayCanvas({ pageWidth, pageHeight, children }) {
  const ref = useRef(null);
  const [size, setSize] = useState({ w: 0, h: 0 });
  useLayoutEffect(() => {
    const el = ref.current;
    if (!el) return undefined;
    const update = () => setSize({ w: el.clientWidth, h: el.clientHeight });
    update();
    const ro = new ResizeObserver(update);
    ro.observe(el);
    return () => ro.disconnect();
  }, []);
  return (
    <div
      ref={ref}
      className="layout-page-canvas"
      style={{ aspectRatio: `${pageWidth} / ${pageHeight}` }}
    >
      {children(size.w, size.h)}
    </div>
  );
}

function LayoutJsonViewer({ jsonDownloadUrl, jsonFileName, originalPdfUrl, onClose }) {
  const [layoutJson, setLayoutJson] = useState(null);
  const [layoutLoading, setLayoutLoading] = useState(true);
  const [layoutError, setLayoutError] = useState(null);
  const [pdfBlobUrl, setPdfBlobUrl] = useState(null);
  const [pdfLoadError, setPdfLoadError] = useState(null);
  const [enabledCategories, setEnabledCategories] = useState({});
  /** Per-word OCR boxes from pages[].words — independent of layout tag toggles. */
  const [showOcrWords, setShowOcrWords] = useState(true);
  /** Hide PDF pane so checkboxes + canvas use full modal width. */
  const [vizExpandNoPdf, setVizExpandNoPdf] = useState(false);

  useEffect(() => {
    let cancelled = false;
    if (!jsonDownloadUrl) return undefined;
    setLayoutLoading(true);
    setLayoutError(null);
    fetch(jsonDownloadUrl, { credentials: 'include' })
      .then((res) => {
        if (!res.ok) throw new Error('Failed to load layout JSON: ' + res.status);
        return res.json();
      })
      .then((data) => { if (!cancelled) setLayoutJson(data); })
      .catch((e) => { if (!cancelled) setLayoutError(e.message || 'Failed to load layout JSON'); })
      .finally(() => { if (!cancelled) setLayoutLoading(false); });
    return () => { cancelled = true; };
  }, [jsonDownloadUrl]);

  useEffect(() => {
    if (!originalPdfUrl) {
      setPdfBlobUrl(null);
      setPdfLoadError(null);
      return undefined;
    }
    setPdfBlobUrl(null);
    setPdfLoadError(null);
    let blobUrlToRevoke = null;
    let cancelled = false;
    fetch(originalPdfUrl, { credentials: 'include' })
      .then((res) => {
        if (!res.ok) throw new Error('Failed to load original PDF');
        return res.blob();
      })
      .then((blob) => {
        if (cancelled) return;
        blobUrlToRevoke = URL.createObjectURL(blob);
        setPdfBlobUrl(blobUrlToRevoke);
      })
      .catch((e) => {
        if (!cancelled) {
          setPdfBlobUrl(null);
          setPdfLoadError(e.message || 'Failed to load original PDF');
        }
      });
    return () => {
      cancelled = true;
      if (blobUrlToRevoke) URL.revokeObjectURL(blobUrlToRevoke);
    };
  }, [originalPdfUrl]);

  const analyzeResult = layoutJson?.analyzeResult ?? layoutJson;

  const hwOffsetSet = useMemo(
    () => buildHwOffsetSet(analyzeResult?.styles),
    [analyzeResult],
  );

  const overlayItems = useMemo(
    () => collectAzureLayoutItems(analyzeResult && typeof analyzeResult === 'object' ? analyzeResult : null),
    [layoutJson],
  );

  const wordItems = useMemo(
    () => collectAzureWordItems(analyzeResult && typeof analyzeResult === 'object' ? analyzeResult : null),
    [layoutJson],
  );

  const layoutCategories = useMemo(
    () => [...new Set(overlayItems.map((it) => it.category))].sort((a, b) => String(a).localeCompare(String(b))),
    [overlayItems],
  );

  useEffect(() => {
    if (!layoutCategories.length) {
      setEnabledCategories({});
      return;
    }
    setEnabledCategories((prev) => {
      const next = { ...prev };
      layoutCategories.forEach((c) => {
        if (next[c] === undefined) next[c] = true;
      });
      Object.keys(next).forEach((k) => {
        if (!layoutCategories.includes(k)) delete next[k];
      });
      return next;
    });
  }, [layoutCategories]);

  const pagesForViewer = useMemo(() => {
    const raw = Array.isArray(analyzeResult?.pages) ? analyzeResult.pages : [];
    const byNum = new Map();
    raw.forEach((page, idx) => {
      const n = Number(page?.pageNumber ?? page?.page_number ?? idx + 1);
      if (!Number.isFinite(n)) return;
      byNum.set(n, {
        width: Number(page?.width) || 1,
        height: Number(page?.height) || 1,
        pageNumber: n,
      });
    });
    const refWH = raw.length
      ? { w: Number(raw[0]?.width) || 8.5, h: Number(raw[0]?.height) || 11 }
      : { w: 8.5, h: 11 };
    const itemPageNums = [
      ...new Set([
        ...overlayItems.map((i) => Number(i.pageNumber)),
        ...wordItems.map((i) => Number(i.pageNumber)),
      ]),
    ].filter((n) => Number.isFinite(n));
    itemPageNums.forEach((n) => {
      if (!byNum.has(n)) {
        byNum.set(n, { width: refWH.w, height: refWH.h, pageNumber: n });
      }
    });
    return [...byNum.entries()].sort((a, b) => a[0] - b[0]).map(([, v]) => v);
  }, [analyzeResult, overlayItems, wordItems]);

  function toNumber(v) {
    const n = Number(v);
    return Number.isFinite(n) ? n : null;
  }
  function polygonBounds(polygon) {
    if (!Array.isArray(polygon) || polygon.length < 4) return null;
    const xs = [];
    const ys = [];
    for (let i = 0; i + 1 < polygon.length; i += 2) {
      const x = toNumber(polygon[i]);
      const y = toNumber(polygon[i + 1]);
      if (x == null || y == null) continue;
      xs.push(x);
      ys.push(y);
    }
    if (!xs.length || !ys.length) return null;
    return { minX: Math.min(...xs), maxX: Math.max(...xs), minY: Math.min(...ys), maxY: Math.max(...ys) };
  }
  function regionBoxStyleFromPolygon(polygon, pageWidth, pageHeight) {
    if (!polygon || !pageWidth || !pageHeight) return null;
    const bounds = polygonBounds(polygon);
    if (!bounds) return null;
    const leftPct = (bounds.minX / pageWidth) * 100;
    const topPct = (bounds.minY / pageHeight) * 100;
    const widthPct = ((bounds.maxX - bounds.minX) / pageWidth) * 100;
    const heightPct = ((bounds.maxY - bounds.minY) / pageHeight) * 100;
    if (![leftPct, topPct, widthPct, heightPct].every(Number.isFinite)) return null;
    return {
      left: `${Math.max(0, Math.min(100, leftPct))}%`,
      top: `${Math.max(0, Math.min(100, topPct))}%`,
      width: `${Math.max(0, Math.min(100, widthPct))}%`,
      height: `${Math.max(0.2, Math.min(100, heightPct))}%`,
    };
  }

  function toggleLayoutCategory(cat) {
    setEnabledCategories((prev) => {
      const cur = prev[cat] !== false;
      return { ...prev, [cat]: !cur };
    });
  }

  return (
    <div
      className="mathpix-viewer-modal mathpix-viewer-modal--layout-fullscreen"
      role="dialog"
      aria-modal="true"
      aria-label="Layout visualization viewer"
    >
      <div className="mathpix-viewer-backdrop" onClick={onClose} />
      <div className="mathpix-viewer-panel layout-viewer-panel">
        <div className="mathpix-viewer-header">
          <h2 className="mathpix-viewer-title">{jsonFileName || 'Layout Visualization'}</h2>
          <button type="button" className="mathpix-viewer-close" onClick={onClose} aria-label="Close">×</button>
        </div>
        <div className="mathpix-viewer-body">
          <div
            className={
              vizExpandNoPdf
                ? 'layout-viewer-body-split layout-viewer-body-split--no-pdf'
                : 'layout-viewer-body-split'
            }
          >
            <div className="layout-viewer-pdf-pane">
              <div className="mathpix-viewer-pdf-header">
                <span>Original PDF</span>
                {originalPdfUrl && <a href={originalPdfUrl} target="_blank" rel="noopener noreferrer" className="link-button" style={{ fontSize: '0.8rem' }}>Open in new tab</a>}
              </div>
              <div className="mathpix-viewer-pdf-frame">
                {pdfLoadError && <p className="mathpix-viewer-error" style={{ color: '#C04829', padding: '0.5rem' }}>{pdfLoadError}</p>}
                {!pdfLoadError && !pdfBlobUrl && <p className="mathpix-viewer-loading" style={{ padding: '0.5rem' }}>Loading PDF…</p>}
                {!pdfLoadError && pdfBlobUrl && <iframe src={pdfBlobUrl} title="Original PDF" style={{ width: '100%', height: '100%', border: 'none' }} />}
              </div>
            </div>
            <div className="layout-viewer-controls-pane" aria-label="Layout and OCR filters">
              <div className="layout-viewer-controls-pdf-toolbar">
                <button
                  type="button"
                  className="layout-viewer-viz-toggle"
                  aria-pressed={vizExpandNoPdf}
                  onClick={() => setVizExpandNoPdf((v) => !v)}
                >
                  {vizExpandNoPdf ? 'Show PDF' : 'Hide PDF'}
                </button>
              </div>
              <hr className="layout-viewer-controls-sep layout-viewer-controls-sep-after-pdf" aria-hidden="true" />
              {!layoutLoading && !layoutError && (
                <>
                  <label
                    className="layout-viewer-control-row layout-viewer-checkbox-label layout-viewer-ocr-label"
                    style={{ display: 'flex', alignItems: 'center' }}
                  >
                    <input
                      type="checkbox"
                      className="layout-viewer-control-checkbox"
                      checked={showOcrWords}
                      disabled={wordItems.length === 0}
                      onChange={() => setShowOcrWords((v) => !v)}
                      style={{ accentColor: LAYOUT_COMPARATOR_WORD_LEGEND.accent }}
                    />
                    <span className="layout-viewer-control-label" style={{ color: LAYOUT_COMPARATOR_WORD_LEGEND.label }}>
                      Words
                    </span>
                  </label>
                  {wordItems.length === 0 && (
                    <p className="layout-viewer-controls-hint">No word regions in JSON</p>
                  )}
                  {layoutCategories.length > 0 && (
                    <>
                      <hr className="layout-viewer-controls-sep" aria-hidden="true" />
                      <div className="layout-viewer-controls-list" role="group">
                        {layoutCategories.map((cat) => {
                          const colors = layoutCategoryColors(cat);
                          const checked = enabledCategories[cat] !== false;
                          return (
                            <label
                              key={cat}
                              className="layout-viewer-control-row layout-viewer-checkbox-label"
                              style={{ display: 'flex', alignItems: 'center' }}
                            >
                              <input
                                type="checkbox"
                                className="layout-viewer-control-checkbox"
                                checked={checked}
                                onChange={() => toggleLayoutCategory(cat)}
                                style={{ accentColor: colors.border }}
                              />
                              <span className="layout-viewer-control-label" style={{ color: colors.text }}>
                                {layoutCategoryDisplayName(cat)}
                              </span>
                            </label>
                          );
                        })}
                      </div>
                    </>
                  )}
                </>
              )}
              {(layoutLoading || layoutError) && (
                <div className="layout-viewer-controls-placeholder" />
              )}
            </div>
            <div className="layout-viewer-canvas-pane">
              <div className="layout-viewer-canvas-body">
                {layoutLoading && <p className="mathpix-viewer-loading">Loading layout JSON…</p>}
                {layoutError && <p className="mathpix-viewer-error" style={{ color: '#C04829' }}>{layoutError}</p>}
                {!layoutLoading && !layoutError && pagesForViewer.length === 0 && (
                  <p className="mathpix-viewer-empty">No pages found in layout JSON.</p>
                )}
                {!layoutLoading && !layoutError && pagesForViewer.length > 0 && (
                  <div className="layout-pages-list">
                    {pagesForViewer.map((pageMeta, idx) => {
                    const pageWidth = pageMeta.width || 1;
                    const pageHeight = pageMeta.height || 1;
                    const pageNumber = pageMeta.pageNumber;
                    const layoutPageItems = overlayItems
                      .filter((it) => Number(it.pageNumber) === Number(pageNumber))
                      .filter((it) => enabledCategories[it.category] !== false);
                    const wordPageItems = showOcrWords
                      ? wordItems.filter((it) => Number(it.pageNumber) === Number(pageNumber))
                      : [];
                    const pageItems = [...layoutPageItems, ...wordPageItems].sort(
                      (a, b) => (a.zIndex ?? 0) - (b.zIndex ?? 0) || String(a.id).localeCompare(String(b.id)),
                    );
                    return (
                      <div key={`layout-page-${pageNumber}-${idx}`} className="layout-page-card">
                        <div className="layout-page-card-header">
                          <strong>Page {pageNumber}</strong>
                          <span>
                            {pageItems.length} region{pageItems.length !== 1 ? 's' : ''} (visible)
                          </span>
                        </div>
                        <LayoutPageOverlayCanvas pageWidth={pageWidth} pageHeight={pageHeight}>
                          {(canvasW, canvasH) => pageItems.map((it) => {
                            const box = regionBoxStyleFromPolygon(it.polygon, pageWidth, pageHeight);
                            if (!box) return null;
                            const isWord = it.kind === 'word';
                            const isFigure = !isWord && it.category === 'figure';
                            const colors = layoutCategoryColors(it.category);
                            const figureDisplayText = isFigure && it.text
                              ? (it.figureType ? `${it.figureType}: ${it.text}` : it.text)
                              : it.text;
                            const title = isWord
                              ? it.text
                              : (isFigure
                                ? (figureDisplayText || layoutCategoryDisplayName(it.category))
                                : layoutCategoryDisplayName(it.category));
                            const isFormulaOcr =
                              !isWord
                              && it.text
                              && (
                                it.category === 'formula'
                                || it.category === 'inlineFormula'
                                || it.category === 'formulaBlock'
                              );
                            let formulaFontPx;
                            if (isFormulaOcr && canvasW > 0 && canvasH > 0) {
                              const fpix = bboxPixelsFromAzurePolygon(
                                it.polygon,
                                pageWidth,
                                pageHeight,
                                canvasW,
                                canvasH,
                              );
                              if (fpix) formulaFontPx = layoutFormulaFontSizePx(fpix.bbHeightPx);
                            }
                            let wordFontPx;
                            let wordRegion;
                            if (isWord) {
                              const isHW = isAzureWordHandwritten(it, hwOffsetSet);
                              wordRegion = layoutComparatorWordRegionStyles(it.confidence, isHW);
                              if (canvasW > 0 && canvasH > 0) {
                                const pix = bboxPixelsFromAzurePolygon(
                                  it.polygon,
                                  pageWidth,
                                  pageHeight,
                                  canvasW,
                                  canvasH,
                                );
                                if (pix) wordFontPx = mainHtmlWordFontSizePx(pix.bbHeightPx);
                              }
                            }
                            if (isWord) {
                              return (
                                <div
                                  key={it.id}
                                  className="layout-overlay-word-wrap"
                                  style={{
                                    ...box,
                                    zIndex: it.zIndex ?? 1,
                                    background: wordRegion.fill,
                                    border: `${wordRegion.borderWidthPx}px solid ${wordRegion.stroke}`,
                                  }}
                                  title={title}
                                >
                                  {it.text ? (
                                    <div
                                      className="layout-overlay-word-text-mainhtml"
                                      style={{
                                        fontSize: wordFontPx ? `${wordFontPx}px` : undefined,
                                        color: wordRegion.textColor,
                                      }}
                                    >
                                      {it.text}
                                    </div>
                                  ) : null}
                                </div>
                              );
                            }
                            if (isFormulaOcr) {
                              const catColors = layoutCategoryColors(it.category);
                              return (
                                <div
                                  key={it.id}
                                  className="layout-overlay-formula-wrap"
                                  style={{
                                    ...box,
                                    zIndex: it.zIndex ?? 1,
                                    background: catColors.fill,
                                    borderColor: catColors.border,
                                  }}
                                  title={it.text}
                                >
                                  <LayoutOverlayFormulaMath
                                    latex={it.text}
                                    category={it.category}
                                    fontSizePx={formulaFontPx}
                                    color={catColors.text}
                                  />
                                </div>
                              );
                            }
                            if (isFigure && it.text) {
                              return (
                                <div
                                  key={it.id}
                                  className="layout-overlay-box layout-overlay-box--figure-alt"
                                  style={{
                                    ...box,
                                    borderColor: colors.border,
                                    background: colors.fill,
                                    zIndex: it.zIndex ?? 1,
                                  }}
                                  title={title}
                                >
                                  <div
                                    className="layout-overlay-box-text"
                                    style={{ color: colors.text }}
                                  >
                                    {figureDisplayText}
                                  </div>
                                </div>
                              );
                            }
                            return (
                              <div
                                key={it.id}
                                className="layout-overlay-box layout-overlay-box--layout-only"
                                style={{
                                  ...box,
                                  borderColor: colors.border,
                                  zIndex: it.zIndex ?? 1,
                                }}
                                title={title}
                              />
                            );
                          })}
                        </LayoutPageOverlayCanvas>
                      </div>
                    );
                    })}
                  </div>
                )}
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}

export function LayoutVisualizationTab({ refreshKey }) {
  const [items, setItems] = useState([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(null);
  const [searchQuery, setSearchQuery] = useState('');
  const [sortBy, setSortBy] = useState('date-desc');
  const [selectedLayout, setSelectedLayout] = useState(null);

  function collectLayoutJsonCandidates(data) {
    if (!data || typeof data !== 'object' || !data.byService) return [];
    const layoutServiceIds = new Set([
      'getLayoutJson',
      'mathpixJsonService',
      'taggingPdf',
      'getSearchablePDF',
      'runPipeline',
      'enhanceLayoutJsonWithMathpixIfPossible',
    ]);
    const out = [];
    Object.entries(data.byService).forEach(([serviceId, serviceData]) => {
      if (!layoutServiceIds.has(serviceId) || !serviceData) return;
      if (Array.isArray(serviceData.files)) {
        serviceData.files.forEach((f) => {
          if (f?.fileName && f.fileName.toLowerCase().endsWith('.json')) out.push({ ...f, serviceId, projectName: null });
        });
      } else if (typeof serviceData === 'object') {
        Object.entries(serviceData).forEach(([projectName, projectData]) => {
          if (!projectData || !Array.isArray(projectData.files)) return;
          projectData.files.forEach((f) => {
            if (f?.fileName && f.fileName.toLowerCase().endsWith('.json')) out.push({ ...f, serviceId, projectName });
          });
        });
      }
    });
    return out;
  }

  useEffect(() => {
    let cancelled = false;
    setLoading(true);
    setError(null);
    async function load() {
      try {
        const res = await fetch('/api/downloads', { credentials: 'include' });
        if (!res.ok) throw new Error('Failed to load downloads');
        const data = await res.json();
        if (cancelled) return;
        const resolved = collectLayoutJsonCandidates(data)
          .map((candidate) => {
            const fileName = candidate?.fileName || '';
            const originalPdfUrl = fileName.endsWith('.mathpix.json')
              ? getOriginalPdfUrlForMathpixStyleJson(fileName, candidate.projectName)
              : getOriginalPdfUrlForAzureLayoutJson(fileName, candidate.projectName);
            return {
              fileName,
              generatedDate: candidate.generatedDate || null,
              downloadUrl: candidate.downloadUrl,
              originalPdfUrl,
              serviceId: candidate.serviceId,
            };
          })
          .filter((item) => !!item.originalPdfUrl);
        if (!cancelled) setItems(resolved);
      } catch (e) {
        if (!cancelled) setError(e.message || 'Failed to load layout files');
      } finally {
        if (!cancelled) setLoading(false);
      }
    }
    load();
    return () => { cancelled = true; };
  }, [refreshKey]);

  const filteredItems = sortFileEntries(
    items.filter((it) => {
      if (!searchQuery.trim()) return true;
      const q = searchQuery.toLowerCase();
      return (
        (it.fileName && it.fileName.toLowerCase().includes(q)) ||
        (it.serviceId && it.serviceId.toLowerCase().includes(q)) ||
        (it.generatedDate && it.generatedDate.toLowerCase().includes(q))
      );
    }),
    sortBy,
  );

  if (loading) return <div className="card form-card" style={{ marginTop: '1.5rem' }}>Loading layout visualization files…</div>;
  if (error) return <div className="card form-card" style={{ marginTop: '1.5rem', color: '#C04829' }}>{error}</div>;

  return (
    <div className="card form-card" style={{ marginTop: '1.5rem' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '1rem', gap: '1rem' }}>
        <div>
          <h2 style={{ fontSize: '1.25rem', margin: 0 }}>Layout Visualization</h2>
          <p style={{ margin: '0.5rem 0 0 0', fontSize: '0.875rem', color: 'var(--muted)' }}>
            Showing layout JSON files in `layoutJson` that have a matching original PDF.
          </p>
        </div>
        <div style={{ display: 'flex', gap: '0.5rem', alignItems: 'flex-end', flexWrap: 'wrap' }}>
          <input
            type="text"
            placeholder="Search files..."
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            style={{ padding: '0.35rem 0.75rem', fontSize: '0.875rem', background: '#f0f2f5', border: '1px solid #ADC7DC', borderRadius: '4px', color: '#1a1d21', minWidth: '220px' }}
          />
          <label style={{ display: 'flex', flexDirection: 'column', alignItems: 'flex-start', gap: '0.25rem', fontSize: '0.875rem', color: '#7C7E7F' }}>
            <span>Sort by</span>
            <select value={sortBy} onChange={(e) => setSortBy(e.target.value)} style={{ padding: '0.35rem 0.5rem', fontSize: '0.875rem', background: '#f0f2f5', border: '1px solid #ADC7DC', borderRadius: '4px', color: '#1a1d21' }}>
              {FILE_SORT_OPTIONS.map((opt) => <option key={opt.id} value={opt.id}>{opt.label}</option>)}
            </select>
          </label>
        </div>
      </div>
      {filteredItems.length === 0 ? (
        <div style={{ padding: '1rem 0.25rem', color: '#7C7E7F' }}>No layout JSON files with matching original PDFs found.</div>
      ) : (
        <div className="layout-files-list">
          {filteredItems.map((item) => (
            <div key={`${item.fileName}-${item.serviceId}`} className="layout-files-row">
              <div style={{ minWidth: 0, flex: 1 }}>
                <div style={{ fontWeight: 600, color: '#1a1d21', wordBreak: 'break-word' }}>{item.fileName}</div>
                <div style={{ fontSize: '0.8rem', color: '#666', marginTop: '0.15rem' }}>
                  {item.serviceId}
                  {item.generatedDate ? ` • ${item.generatedDate}` : ''}
                </div>
              </div>
              <button
                type="button"
                onClick={() => setSelectedLayout(item)}
                style={{ padding: '0.35rem 0.75rem', fontSize: '0.8rem', background: '#00205B', color: '#fff', border: 'none', borderRadius: '4px', cursor: 'pointer', whiteSpace: 'nowrap' }}
              >
                {item.fileName.endsWith('.mathpix.json') ? 'View' : 'Show Layout'}
              </button>
            </div>
          ))}
        </div>
      )}

      {selectedLayout && (
        selectedLayout.fileName.endsWith('.mathpix.json') ? (
          <MathpixJsonViewer
            downloadUrl={selectedLayout.downloadUrl}
            fileName={selectedLayout.fileName}
            onClose={() => setSelectedLayout(null)}
            pdfPaneLeft
          />
        ) : (
          <LayoutJsonViewer
            jsonDownloadUrl={selectedLayout.downloadUrl}
            jsonFileName={selectedLayout.fileName}
            originalPdfUrl={selectedLayout.originalPdfUrl}
            onClose={() => setSelectedLayout(null)}
          />
        )
      )}
    </div>
  );
}
