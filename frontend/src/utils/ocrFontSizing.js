/**
 * OCR word font sizing — mirrors {@code edu.rice.mea.icr.pdfDoc.OcrFontSizing} used when
 * generating searchable PDF (Courier, start 17pt, fit width to bounding box).
 */

let measureCanvas;
function getMeasureContext() {
  if (typeof document === 'undefined') return null;
  if (!measureCanvas) measureCanvas = document.createElement('canvas');
  return measureCanvas.getContext('2d');
}

function polygonBounds(polygon) {
  if (!Array.isArray(polygon) || polygon.length < 4) return null;
  const xs = [];
  const ys = [];
  for (let i = 0; i + 1 < polygon.length; i += 2) {
    const x = Number(polygon[i]);
    const y = Number(polygon[i + 1]);
    if (!Number.isFinite(x) || !Number.isFinite(y)) continue;
    xs.push(x);
    ys.push(y);
  }
  if (!xs.length) return null;
  return { minX: Math.min(...xs), maxX: Math.max(...xs), minY: Math.min(...ys), maxY: Math.max(...ys) };
}

/**
 * Bounding box size in CSS pixels for a word region on the visualization canvas.
 * @param polygon Azure word polygon (page coordinates)
 * @param pageWidth Azure page width (same units as polygon)
 * @param pageHeight Azure page height
 * @param canvasWidthPx rendered .layout-page-canvas width
 * @param canvasHeightPx rendered .layout-page-canvas height
 */
export function bboxPixelsFromAzurePolygon(polygon, pageWidth, pageHeight, canvasWidthPx, canvasHeightPx) {
  const b = polygonBounds(polygon);
  if (!b || !pageWidth || !pageHeight || canvasWidthPx <= 0 || canvasHeightPx <= 0) return null;
  const wNorm = (b.maxX - b.minX) / pageWidth;
  const hNorm = (b.maxY - b.minY) / pageHeight;
  return {
    bbWidthPx: wNorm * canvasWidthPx,
    bbHeightPx: hNorm * canvasHeightPx,
  };
}

/**
 * Same algorithm as OcrFontSizing.calculateFontSize (PDF Courier): fit string width to bbWidthPx.
 */
export function calculateOcrFontSizePx(text, bbWidthPx, _bbHeightPx) {
  if (!text || !Number.isFinite(bbWidthPx) || bbWidthPx <= 0) return 12;
  const ctx = getMeasureContext();
  if (!ctx) return 12;

  let fontSize = 17;
  const measure = (fs) => {
    ctx.font = `${fs}px Courier, "Courier New", monospace`;
    return ctx.measureText(text).width;
  };

  let textWidth = measure(fontSize);
  if (textWidth > bbWidthPx) {
    while (textWidth > bbWidthPx && fontSize > 1) {
      fontSize -= 1;
      textWidth = measure(fontSize);
    }
  } else if (textWidth < bbWidthPx) {
    while (textWidth < bbWidthPx && fontSize < 500) {
      fontSize += 1;
      textWidth = measure(fontSize);
    }
  }
  return Math.max(1, Math.round(fontSize));
}
