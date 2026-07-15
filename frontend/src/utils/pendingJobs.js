const STORAGE_KEY = 'aura_pending_jobs';

export function getPendingJobs() {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

export function addPendingJob(jobId, serviceName) {
  if (!jobId) return;
  const list = getPendingJobs();
  if (list.some((j) => j.jobId === jobId)) return;
  list.push({ jobId, serviceName: serviceName || '', submittedAt: Date.now() });
  localStorage.setItem(STORAGE_KEY, JSON.stringify(list));
}

export function removePendingJob(jobId) {
  const list = getPendingJobs().filter((j) => j.jobId !== jobId);
  localStorage.setItem(STORAGE_KEY, JSON.stringify(list));
}

export function countActivePendingJobs() {
  return getPendingJobs().length;
}
