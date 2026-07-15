/**
 * Shared helpers for Mathpix JSON viewer and layout visualization (PDF URLs, strings).
 */

export function firstNonEmptyString(...candidates) {
  for (const c of candidates) {
    if (c != null && String(c).trim()) return String(c);
  }
  return null;
}

export function getBackendBaseUrl() {
  return (typeof import.meta !== 'undefined' && import.meta.env && import.meta.env.DEV)
    ? 'http://localhost:8081'
    : (typeof window !== 'undefined' ? window.location.origin : '');
}

/**
 * @param {string} fileName
 * @param {string | null | undefined} projectName - if set, original PDF is resolved under `projects/<project>/` (parent of layoutJson), not user root
 */
export function getOriginalPdfUrlForMathpixStyleJson(fileName, projectName) {
  const backendBase = getBackendBaseUrl();
  if (!fileName || !fileName.endsWith('.mathpix.json')) return null;
  const withoutExt = fileName.slice(0, -'.mathpix.json'.length);
  const m = withoutExt.match(/^(.*)_(all|\d+(?:-\d+)?)$/);
  const baseName = m ? m[1] : withoutExt;
  if (!baseName) return null;
  const q = projectName ? `?project=${encodeURIComponent(projectName)}` : '';
  return `${backendBase}/download/original/${encodeURIComponent(`${baseName}.pdf`)}${q}`;
}

/**
 * Azure layout JSON names are typically `&lt;sourcePdfName&gt;.json` (e.g. `doc.pdf.json`).
 * @param {string | null | undefined} projectName - if set, PDF is read from project folder (sibling of layoutJson)
 */
export function getOriginalPdfUrlForAzureLayoutJson(fileName, projectName) {
  const backendBase = getBackendBaseUrl();
  if (!fileName || !fileName.endsWith('.json')) return null;
  let originalPdfName = fileName.slice(0, -'.json'.length);
  if (!originalPdfName) return null;

  // Handle enhanced layout naming, e.g.:
  // - <doc>.pdf.mathpix-layout.json
  // - <doc>.pdf.mathpix-layout_preMathpix_YYYYMMDD_HHMMSS.json (dump backup)
  //
  // For these, the actual source is <doc>.pdf.
  originalPdfName = originalPdfName
    .replace(/\.mathpix-layout(?:_preMathpix_\d{8}_\d{6})?$/i, '');

  // Final safety: if we still have extra suffix after the real PDF name, trim at last ".pdf".
  // This covers any other future naming conventions layered after ".pdf".
  const pdfIdx = originalPdfName.toLowerCase().lastIndexOf('.pdf');
  if (pdfIdx >= 0) {
    originalPdfName = originalPdfName.slice(0, pdfIdx + 4);
  }

  if (!originalPdfName.toLowerCase().endsWith('.pdf')) return null;
  const q = projectName ? `?project=${encodeURIComponent(projectName)}` : '';
  return `${backendBase}/download/original/${encodeURIComponent(originalPdfName)}${q}`;
}

/** Sort options for download / layout file lists. */
export const FILE_SORT_OPTIONS = [
  { id: 'name-asc', label: 'Filename (A–Z)' },
  { id: 'name-desc', label: 'Filename (Z–A)' },
  { id: 'date-desc', label: 'Date generated (newest)' },
  { id: 'date-asc', label: 'Date generated (oldest)' },
];

/** Parse backend `generatedDate` (`yyyy-MM-dd HH:mm:ss`) to epoch ms for sorting. */
export function parseGeneratedDateMs(generatedDate) {
  if (!generatedDate) return 0;
  const ms = Date.parse(String(generatedDate).replace(' ', 'T'));
  return Number.isNaN(ms) ? 0 : ms;
}

function compareFileName(a, b) {
  return (a.fileName || '').localeCompare(b.fileName || '', undefined, { sensitivity: 'base' });
}

/** @param {Array<{ fileName?: string, generatedDate?: string }>} entries */
export function sortFileEntries(entries, sortBy) {
  const sorted = [...entries];
  switch (sortBy) {
    case 'name-desc':
      sorted.sort((a, b) => compareFileName(b, a));
      break;
    case 'date-desc':
      sorted.sort((a, b) => {
        const diff = parseGeneratedDateMs(b.generatedDate) - parseGeneratedDateMs(a.generatedDate);
        return diff !== 0 ? diff : compareFileName(a, b);
      });
      break;
    case 'date-asc':
      sorted.sort((a, b) => {
        const diff = parseGeneratedDateMs(a.generatedDate) - parseGeneratedDateMs(b.generatedDate);
        return diff !== 0 ? diff : compareFileName(a, b);
      });
      break;
    default:
      sorted.sort(compareFileName);
  }
  return sorted;
}
