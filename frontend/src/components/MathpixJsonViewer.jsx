import { useEffect, useRef, useState } from 'react';
import katex from 'katex';
import { firstNonEmptyString, getOriginalPdfUrlForMathpixStyleJson } from '../utils/viewerUtils.js';

function normalizePossiblyDoubleEscapedLatex(str) {
  if (str == null) return str;
  const s = String(str);
  // Some backends / JSON pipelines produce strings with an extra escaping layer,
  // causing KaTeX delimiters and commands to appear like "\\(" or "\\rho".
  // Collapsing "\\\\" -> "\\" fixes both delimiter detection and KaTeX parsing.
  return s.replace(/\\\\/g, '\\');
}

function renderLatex(latexStr, displayMode = true) {
  if (!latexStr || !String(latexStr).trim()) return null;
  try {
    const html = katex.renderToString(normalizePossiblyDoubleEscapedLatex(latexStr).trim(), {
      throwOnError: false,
      displayMode,
      output: 'html',
    });
    if (html && !html.includes('katex-error')) {
      return <span dangerouslySetInnerHTML={{ __html: html }} />;
    }
  } catch (_) {}
  return null;
}

function renderTextWithInlineMath(str) {
  if (str == null || typeof str !== 'string') return [str];
  const parts = [];
  const s = normalizePossiblyDoubleEscapedLatex(str);
  const regex = /(\\\[[\s\S]*?\\\]|\\\([\s\S]*?\\\)|\$\$[\s\S]*?\$\$|\$[^$\n]+\$)/g;
  let lastIndex = 0;
  let match;
  while ((match = regex.exec(s)) !== null) {
    if (match.index > lastIndex) {
      parts.push(<span key={parts.length} className="mathpix-viewer-text">{s.slice(lastIndex, match.index)}</span>);
    }
    const raw = match[1];
    const isDisplay = raw.startsWith('\\[') || raw.startsWith('$$');
    const latex = raw
      .replace(/^\\\[|\\\]$/g, '')
      .replace(/^\\\(|\\\)$/g, '')
      .replace(/^\$\$|\$\$/g, '')
      .replace(/^\$|\$$/g, '')
      .trim();
    const rendered = renderLatex(latex, isDisplay);
    parts.push(
      rendered != null ? (
        <span key={parts.length} className={isDisplay ? 'mathpix-viewer-math-inline-wrap' : 'mathpix-viewer-math-inline'}>
          {rendered}
        </span>
      ) : (
        <code key={parts.length} className="mathpix-viewer-latex-raw-inline">{raw}</code>
      ),
    );
    lastIndex = regex.lastIndex;
  }
  if (lastIndex < s.length) {
    parts.push(<span key={parts.length} className="mathpix-viewer-text">{s.slice(lastIndex)}</span>);
  }
  return parts.length ? parts : [<span key="0" className="mathpix-viewer-text">{s}</span>];
}

function MathpixBlock({ block, blockIndex }) {
  if (block == null) return null;
  const text = firstNonEmptyString(
    block.text,
    block.text_display,
    block.txt,
    typeof block === 'string' ? block : null,
  );
  const latex = block.latex ?? block.latex_styled ?? block.tex ?? (block.type === 'math' && (block.value ?? block.content ?? block.latex));
  const mmd = block.mmd;
  const elements = [];

  if (text) {
    elements.push(
      <span key="t" className="mathpix-viewer-text-wrap">
        {renderTextWithInlineMath(String(text))}
      </span>,
    );
  }
  if (latex && String(latex).trim()) {
    const rendered = renderLatex(String(latex), true);
    if (rendered) {
      elements.push(<div key="l" className="mathpix-viewer-math">{rendered}</div>);
    } else {
      elements.push(<pre key="l" className="mathpix-viewer-latex-raw">{String(latex)}</pre>);
    }
  }
  if (mmd && String(mmd).trim() && elements.length === 0) {
    elements.push(
      <span key="m" className="mathpix-viewer-mmd-wrap">
        {renderTextWithInlineMath(String(mmd))}
      </span>,
    );
  }
  if (elements.length === 0 && block.type) {
    const hasLayoutMeta =
      block.region != null
      || (Array.isArray(block.cnt) && block.cnt.length > 0)
      || block.id != null;
    const hasNoDisplayContent = !firstNonEmptyString(block.text, block.text_display, block.txt);
    if (hasLayoutMeta && hasNoDisplayContent && !block.latex && !block.mmd) {
      return null;
    }
    if (typeof block.value !== 'undefined' && block.value !== null && String(block.value).trim()) {
      elements.push(<span key="r" className="mathpix-viewer-raw">{String(block.value)}</span>);
    }
  }

  return (
    <div className="mathpix-viewer-block" data-block-index={blockIndex}>
      {elements.length ? elements : null}
    </div>
  );
}

export function MathpixJsonViewer({ downloadUrl, fileName, onClose, pdfPaneLeft = false }) {
  const [json, setJson] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(null);
  const [pdfBlobUrl, setPdfBlobUrl] = useState(null);
  const [pdfLoadError, setPdfLoadError] = useState(null);
  const [splitPanePct, setSplitPanePct] = useState(() => (pdfPaneLeft ? 62 : 40));
  const [isResizing, setIsResizing] = useState(false);
  const splitRef = useRef(null);

  useEffect(() => {
    let cancelled = false;
    if (!downloadUrl) return;
    setLoading(true);
    setError(null);
    fetch(downloadUrl, { credentials: 'include' })
      .then((res) => {
        if (!res.ok) throw new Error('Failed to load file: ' + res.status);
        return res.json();
      })
      .then((data) => {
        if (!cancelled) setJson(data);
      })
      .catch((e) => {
        if (!cancelled) setError(e.message || 'Failed to load JSON');
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => { cancelled = true; };
  }, [downloadUrl]);

  function collectBlocks(data) {
    if (data == null) return [];
    const blocks = [];
    if (Array.isArray(data)) {
      data.forEach((page) => {
        if (page && typeof page === 'object' && Array.isArray(page.lines)) {
          page.lines.forEach((line) => blocks.push(line));
        } else if (page && typeof page === 'object' && Array.isArray(page.content)) {
          page.content.forEach((c) => blocks.push(c));
        } else if (page && typeof page === 'object') {
          blocks.push(page);
        }
      });
      return blocks;
    }
    if (data.pages && Array.isArray(data.pages)) {
      data.pages.forEach((page) => {
        if (page && Array.isArray(page.lines)) {
          page.lines.forEach((line) => blocks.push(line));
        } else if (page && Array.isArray(page.content)) {
          page.content.forEach((c) => blocks.push(c));
        } else if (page && typeof page === 'object') {
          blocks.push(page);
        }
      });
      return blocks;
    }
    if (data.lines && Array.isArray(data.lines)) return data.lines;
    if (data.content && Array.isArray(data.content)) return data.content;
    if (Array.isArray(data.blocks)) return data.blocks;
    return [data];
  }

  const blocks = json ? collectBlocks(json) : [];
  const originalPdfUrl = getOriginalPdfUrlForMathpixStyleJson(fileName);

  useEffect(() => {
    if (!originalPdfUrl) {
      setPdfBlobUrl(null);
      setPdfLoadError(null);
      return;
    }
    setPdfBlobUrl(null);
    setPdfLoadError(null);
    let blobUrlToRevoke = null;
    let cancelled = false;
    fetch(originalPdfUrl, { credentials: 'include' })
      .then((res) => {
        if (!res.ok) throw new Error('PDF not found or failed to load');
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
          setPdfLoadError(e.message || 'Failed to load PDF');
        }
      });
    return () => {
      cancelled = true;
      if (blobUrlToRevoke) URL.revokeObjectURL(blobUrlToRevoke);
    };
  }, [originalPdfUrl]);

  useEffect(() => {
    if (!isResizing) return undefined;
    const minPct = 20;
    const maxPct = 80;
    function updateFromClientX(clientX) {
      if (!splitRef.current) return;
      const rect = splitRef.current.getBoundingClientRect();
      if (!rect.width) return;
      const rawPct = ((clientX - rect.left) / rect.width) * 100;
      setSplitPanePct(Math.max(minPct, Math.min(maxPct, rawPct)));
    }
    function onMouseMove(e) { updateFromClientX(e.clientX); }
    function onMouseUp() { setIsResizing(false); }
    function onTouchMove(e) {
      if (e.touches && e.touches[0]) updateFromClientX(e.touches[0].clientX);
    }
    function onTouchEnd() { setIsResizing(false); }
    window.addEventListener('mousemove', onMouseMove);
    window.addEventListener('mouseup', onMouseUp);
    window.addEventListener('touchmove', onTouchMove, { passive: true });
    window.addEventListener('touchend', onTouchEnd);
    return () => {
      window.removeEventListener('mousemove', onMouseMove);
      window.removeEventListener('mouseup', onMouseUp);
      window.removeEventListener('touchmove', onTouchMove);
      window.removeEventListener('touchend', onTouchEnd);
    };
  }, [isResizing]);

  const jsonPaneContent = (
    <>
      {loading && <p className="mathpix-viewer-loading">Loading…</p>}
      {error && <p className="mathpix-viewer-error" style={{ color: '#C04829' }}>{error}</p>}
      {!loading && !error && blocks.length === 0 && <p className="mathpix-viewer-empty">No content to display. The file may use an unsupported structure.</p>}
      {!loading && !error && blocks.length > 0 && <div className="mathpix-viewer-content">{blocks.map((block, i) => <MathpixBlock key={i} block={block} blockIndex={i} />)}</div>}
    </>
  );

  const pdfPaneContent = (
    <>
      <div className="mathpix-viewer-pdf-header">
        <span>Original PDF</span>
        {originalPdfUrl && (
          <a href={originalPdfUrl} target="_blank" rel="noopener noreferrer" className="link-button" style={{ fontSize: '0.8rem' }}>
            Open in new tab
          </a>
        )}
      </div>
      <div className="mathpix-viewer-pdf-frame">
        {pdfLoadError && <p className="mathpix-viewer-error" style={{ color: '#C04829', padding: '0.5rem' }}>{pdfLoadError}</p>}
        {!pdfLoadError && !pdfBlobUrl && <p className="mathpix-viewer-loading" style={{ padding: '0.5rem' }}>Loading PDF…</p>}
        {!pdfLoadError && pdfBlobUrl && <iframe src={pdfBlobUrl} title="Original PDF" style={{ width: '100%', height: '100%', border: 'none' }} />}
      </div>
    </>
  );

  const divider = originalPdfUrl ? (
    <div
      className={`mathpix-viewer-divider ${isResizing ? 'is-resizing' : ''}`}
      role="separator"
      aria-orientation="vertical"
      aria-label="Resize panels"
      onMouseDown={(e) => { e.preventDefault(); setIsResizing(true); }}
      onTouchStart={() => setIsResizing(true)}
    />
  ) : null;

  const firstColW = `${splitPanePct}%`;
  const secondColW = `calc(${100 - splitPanePct}% - 0.5rem)`;

  return (
    <div className="mathpix-viewer-modal" role="dialog" aria-modal="true" aria-label="Mathpix JSON viewer">
      <div className="mathpix-viewer-backdrop" onClick={onClose} />
      <div className={pdfPaneLeft ? 'mathpix-viewer-panel layout-viewer-panel' : 'mathpix-viewer-panel'}>
        <div className="mathpix-viewer-header">
          <h2 className="mathpix-viewer-title">{fileName || 'Mathpix JSON'}</h2>
          <button type="button" className="mathpix-viewer-close" onClick={onClose} aria-label="Close">×</button>
        </div>
        <div className="mathpix-viewer-body">
          <div
            ref={splitRef}
            className={
              originalPdfUrl
                ? `mathpix-viewer-body-split ${pdfPaneLeft ? 'mathpix-viewer-split-pdf-left' : ''} ${isResizing ? 'is-resizing' : ''}`
                : 'mathpix-viewer-body-single'
            }
          >
            {!originalPdfUrl ? (
              <div className="mathpix-viewer-json-pane">{jsonPaneContent}</div>
            ) : pdfPaneLeft ? (
              <>
                <div className="mathpix-viewer-pdf-pane" style={{ width: firstColW }}>{pdfPaneContent}</div>
                {divider}
                <div className="mathpix-viewer-json-pane" style={{ width: secondColW }}>{jsonPaneContent}</div>
              </>
            ) : (
              <>
                <div className="mathpix-viewer-json-pane" style={{ width: firstColW }}>{jsonPaneContent}</div>
                {divider}
                <div className="mathpix-viewer-pdf-pane" style={{ width: secondColW }}>{pdfPaneContent}</div>
              </>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
