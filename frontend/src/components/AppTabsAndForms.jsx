import { useEffect, useState } from 'react';
import { FILE_SORT_OPTIONS, sortFileEntries } from '../utils/viewerUtils.js';
import { addPendingJob } from '../utils/pendingJobs.js';

const SERVICES = [
  { id: 'runPipeline', label: 'Run AURA Pipeline', needsProject: false, needsFile: false, needsMultipleFiles: false },
  { id: 'getOCR', label: 'Get OCR', needsProject: true, needsFile: false, needsMultipleFiles: false },
  { id: 'getSearchablePDF', label: 'Get AURA Searchable PDF', needsProject: false, needsFile: false, needsMultipleFiles: false },
  { id: 'getAzureSearchablePDF', label: 'Get Azure Searchable PDF', needsProject: true, needsFile: false, needsMultipleFiles: false },
  { id: 'getLayoutJson', label: 'Get Layout JSON', needsProject: false, needsFile: false, needsMultipleFiles: false },
  // Special: supports either project mode (no files) or upload mode (multiple files)
  { id: 'enhanceLayoutJsonWithMathpixIfPossible', label: 'Enhance Layout JSON (Mathpix)', needsProject: false, needsFile: false, needsMultipleFiles: false },
  { id: 'taggingPdf', label: 'Get Accessible PDF (PDF/UA-2)', needsProject: false, needsFile: false, needsMultipleFiles: false },
  { id: 'exportPageText', label: 'Export Page Text (ZIP)', needsProject: false, needsFile: false, needsMultipleFiles: false },
  { id: 'generateAccessibilityReport', label: 'Generate Accessibility Report', needsProject: false, needsFile: false, needsMultipleFiles: false },
  { id: 'loadToDB', label: 'Load to DB', needsProject: true, needsFile: false, needsMultipleFiles: false },
  { id: 'detectDigitalBorn', label: 'Detect digital-born PDFs (CSV)', needsProject: false, needsFile: false, needsMultipleFiles: false },
  { id: 'mathpixJsonService', label: 'Upload & Mathpix JSON', needsProject: false, needsFile: true, needsMultipleFiles: false },
];

const SERVICE_OPTIONS = [
  { id: 'runPipeline', label: 'Run AURA Pipeline' },
  { id: 'getOCR', label: 'Get OCR' },
  { id: 'getSearchablePDF', label: 'Get AURA Searchable PDF' },
  { id: 'getAzureSearchablePDF', label: 'Get Azure Searchable PDF' },
  { id: 'getLayoutJson', label: 'Get Layout JSON' },
  { id: 'enhanceLayoutJsonWithMathpixIfPossible', label: 'Enhance Layout JSON (Mathpix)' },
  { id: 'taggingPdf', label: 'Get Accessible PDF (PDF/UA-2)' },
  { id: 'exportPageText', label: 'Export Page Text (ZIP)' },
  { id: 'generateAccessibilityReport', label: 'Generate Accessibility Report' },
  { id: 'loadToDB', label: 'Load to DB' },
  { id: 'detectDigitalBorn', label: 'Detect digital-born PDFs (CSV)' },
  { id: 'mathpixJsonService', label: 'Upload & Mathpix JSON' },
];

const SERVICE_LABELS = {
  runPipeline: 'Run AURA Pipeline',
  uploadSearchablePDF: 'Get AURA Searchable PDF',
  mathpixJsonService: 'Upload & Mathpix JSON',
  getSearchablePDF: 'Get AURA Searchable PDF',
  getAzureSearchablePDF: 'Get Azure Searchable PDF',
  getOCR: 'Get OCR',
  getLayoutJson: 'Get Layout JSON',
  enhanceLayoutJsonWithMathpixIfPossible: 'Enhance Layout JSON (Mathpix)',
  taggingPdf: 'Get Accessible PDF (PDF/UA-2)',
  exportPageText: 'Export Page Text (ZIP)',
  generateAccessibilityReport: 'Generate Accessibility Report',
  detectDigitalBorn: 'Detect digital-born PDFs (CSV)',
};

const ROLE_OPTIONS = [{ id: 'admin', label: 'Admin' }];

/** Pipeline steps in execution order (must match DocService.PIPELINE_SERVICE_ORDER). */
const PIPELINE_STEPS = [
  { id: 'detectDigitalBorn', label: 'Detect digital-born PDFs (CSV report)' },
  { id: 'getSearchablePDF', label: 'Get AURA Searchable PDF (OCR overlay)' },
  { id: 'taggingPdf', label: 'Get Accessible PDF (PDF/UA-2)' },
  { id: 'generateAccessibilityReport', label: 'Generate Accessibility Report' },
];

const DEFAULT_PIPELINE_STEPS = {
  detectDigitalBorn: false,
  getSearchablePDF: true,
  taggingPdf: false,
  generateAccessibilityReport: false,
};

/** Legacy service ids hidden from service pickers (merged or retired). */
const HIDDEN_LEGACY_SERVICES = new Set(['upload', 'uploadLayoutJson', 'uploadSearchablePDF']);

function normalizeProjectNameForDisplay(serviceId, projectName) {
  if ((serviceId === 'taggingPdf' || serviceId === 'exportPageText' || serviceId === 'generateAccessibilityReport' || serviceId === 'getLayoutJson' || serviceId === 'getSearchablePDF' || serviceId === 'uploadSearchablePDF' || serviceId === 'detectDigitalBorn') && projectName === 'upload') return null;
  return projectName;
}

function projectBucketKey(serviceId, projectName) {
  if ((serviceId === 'taggingPdf' || serviceId === 'exportPageText' || serviceId === 'generateAccessibilityReport' || serviceId === 'getLayoutJson' || serviceId === 'getSearchablePDF' || serviceId === 'uploadSearchablePDF' || serviceId === 'detectDigitalBorn') && (projectName == null || projectName === '')) return 'upload';
  return projectName;
}

function normalizeServiceIdForDisplay(serviceId) {
  return serviceId === 'uploadSearchablePDF' ? 'getSearchablePDF' : serviceId;
}

const SERVICE_LABELS_JOBS = {
  runPipeline: 'Run AURA Pipeline',
  upload: 'Upload & OCR',
  uploadSearchablePDF: 'Get AURA Searchable PDF',
  uploadLayoutJson: 'Upload & Get Layout JSON',
  mathpixJsonService: 'Upload & Mathpix JSON',
  getOCR: 'Get OCR',
  getSearchablePDF: 'Get AURA Searchable PDF',
  getAzureSearchablePDF: 'Get Azure Searchable PDF',
  getLayoutJson: 'Get Layout JSON',
  enhanceLayoutJsonWithMathpixIfPossible: 'Enhance Layout JSON (Mathpix)',
  taggingPdf: 'Get Accessible PDF (PDF/UA-2)',
  exportPageText: 'Export Page Text (ZIP)',
  generateAccessibilityReport: 'Generate Accessibility Report',
  loadToDB: 'Load to DB',
  detectDigitalBorn: 'Detect digital-born PDFs (CSV)',
};

/** Format job timestamps in the browser's local timezone. */
function formatJobTimestamp(iso) {
  if (!iso) return '—';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return String(iso);
  return d.toLocaleString(undefined, { dateStyle: 'short', timeStyle: 'medium' });
}

export function LoginForm({ onSuccess, onError }) {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [loading, setLoading] = useState(false);
  async function handleSubmit(e) {
    e.preventDefault();
    if (!username.trim() || !password) return;
    setLoading(true);
    onError(null);
    try {
      const res = await fetch('/login', {
        method: 'POST',
        headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        body: new URLSearchParams({ username: username.trim(), password }),
        credentials: 'include',
      });
      const data = await res.json().catch(() => ({}));
      if (res.ok) onSuccess(data);
      else onError(data.error || 'Login failed');
    } catch (err) {
      onError('Network error: ' + err.message);
    } finally {
      setLoading(false);
    }
  }
  return (
    <div className="card form-card">
      <p className="form-intro">Sign in to use AURA OCR services.</p>
      <form onSubmit={handleSubmit}>
        <div className="form-row"><label><span>Username</span><input type="text" value={username} onChange={(e) => setUsername(e.target.value)} placeholder="Username" autoComplete="username" disabled={loading} /></label></div>
        <div className="form-row"><label><span>Password</span><input type="password" value={password} onChange={(e) => setPassword(e.target.value)} placeholder="Password" autoComplete="current-password" disabled={loading} /></label></div>
        <button type="submit" disabled={loading || !username.trim() || !password}>{loading ? 'Signing in…' : 'Sign in'}</button>
      </form>
    </div>
  );
}

export function AddUserForm({ onSuccess, onError }) {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [active, setActive] = useState(true);
  const [services, setServices] = useState(() => SERVICE_OPTIONS.map((s) => s.id));
  const [loading, setLoading] = useState(false);
  function toggleService(id) { setServices((prev) => (prev.includes(id) ? prev.filter((s) => s !== id) : [...prev, id])); }
  async function handleSubmit(e) {
    e.preventDefault();
    if (!username.trim()) return onError('Username is required');
    if (!/^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$/.test(username.trim())) {
      return onError('Username must be letters, digits, underscore, or hyphen only (no file paths).');
    }
    if (!password) return onError('Password is required');
    if (password !== confirmPassword) return onError('Passwords do not match');
    setLoading(true);
    onError(null);
    try {
      const res = await fetch('/api/admin/users', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        credentials: 'include',
        body: JSON.stringify({ username: username.trim(), password, active, serviceNames: services }),
      });
      const data = await res.json().catch(() => ({}));
      if (res.ok) {
        onSuccess(data);
        setUsername('');
        setPassword('');
        setConfirmPassword('');
        setServices(SERVICE_OPTIONS.map((s) => s.id));
      } else onError(data.error || 'Failed to create user');
    } catch (err) { onError('Network error: ' + err.message); } finally { setLoading(false); }
  }
  return (
    <div className="card form-card">
      <h2 className="form-card-title">Add user</h2>
      <p className="form-intro">Create a new user and assign service access. Password is stored hashed (bcrypt).</p>
      <form onSubmit={handleSubmit}>
        <div className="form-row"><label><span>Username</span><input type="text" value={username} onChange={(e) => setUsername(e.target.value)} placeholder="e.g. jsmith" autoComplete="off" disabled={loading} /></label></div>
        <p style={{ margin: '-0.5rem 0 1rem', fontSize: '0.8rem', color: '#7C7E7F' }}>Short login name only — not a file path or PDF name.</p>
        <div className="form-row">
          <label><span>Password</span><input type="password" value={password} onChange={(e) => setPassword(e.target.value)} placeholder="Password" autoComplete="new-password" disabled={loading} /></label>
          <label><span>Confirm password</span><input type="password" value={confirmPassword} onChange={(e) => setConfirmPassword(e.target.value)} placeholder="Confirm password" autoComplete="new-password" disabled={loading} /></label>
        </div>
        <div className="form-row"><label className="checkbox-label"><input type="checkbox" checked={active} onChange={(e) => setActive(e.target.checked)} disabled={loading} /><span>Active (can sign in)</span></label></div>
        <div className="form-row"><span className="label-span">Service access</span><div className="checkbox-group">{SERVICE_OPTIONS.map((s) => <label key={s.id} className="checkbox-label"><input type="checkbox" checked={services.includes(s.id)} onChange={() => toggleService(s.id)} disabled={loading} /><span>{s.label}</span></label>)}</div></div>
        <button type="submit" disabled={loading}>{loading ? 'Creating…' : 'Create user'}</button>
      </form>
    </div>
  );
}

export function ManageUsers({ onRefresh }) {
  const [users, setUsers] = useState([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(null);
  const [editingUser, setEditingUser] = useState(null);
  const [editForm, setEditForm] = useState({ active: true, password: '', serviceNames: [], roleNames: [] });
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState(null);
  const [searchQuery, setSearchQuery] = useState('');
  const [currentPage, setCurrentPage] = useState(1);
  const itemsPerPage = 15;
  useEffect(() => { fetchUsers(); }, []);
  async function fetchUsers() {
    setLoading(true); setError(null);
    try {
      const res = await fetch('/api/admin/users', { credentials: 'include' });
      if (res.ok) {
        const data = await res.json();
        if (Array.isArray(data)) setUsers(data);
        else { setUsers([]); setError('Invalid data format received'); }
      } else setError('Failed to load users: ' + await res.text().catch(() => 'Unknown error'));
    } catch (e) { setError('Error: ' + e.message); } finally { setLoading(false); }
  }
  function handleEdit(user) {
    setEditingUser(user);
    setEditForm({
      active: user.active,
      password: '',
      serviceNames: [...new Set((user.services || [])
        .map((id) => (id === 'uploadSearchablePDF' ? 'getSearchablePDF' : id))
        .filter((id) => !HIDDEN_LEGACY_SERVICES.has(id)))],
      roleNames: [...(user.roles || [])],
    });
    setSaveError(null);
  }
  function toggleService(id) { setEditForm((prev) => ({ ...prev, serviceNames: prev.serviceNames.includes(id) ? prev.serviceNames.filter((s) => s !== id) : [...prev.serviceNames, id] })); }
  function toggleRole(id) { setEditForm((prev) => ({ ...prev, roleNames: prev.roleNames.includes(id) ? prev.roleNames.filter((r) => r !== id) : [...prev.roleNames, id] })); }
  async function handleSave() {
    setSaving(true); setSaveError(null);
    try {
      const body = {
        active: editForm.active,
        serviceNames: editForm.serviceNames.filter((id) => !HIDDEN_LEGACY_SERVICES.has(id)),
        roleNames: editForm.roleNames,
      };
      if (editForm.password) body.password = editForm.password;
      const res = await fetch(`/api/admin/users/${editingUser.userId}`, { method: 'PATCH', headers: { 'Content-Type': 'application/json' }, credentials: 'include', body: JSON.stringify(body) });
      const data = await res.json().catch(() => ({}));
      if (res.ok) { setEditingUser(null); fetchUsers(); if (onRefresh) onRefresh(); } else setSaveError(data.error || 'Failed to update user');
    } catch (e) { setSaveError('Error: ' + e.message); } finally { setSaving(false); }
  }
  async function handleToggleActive(user) {
    try {
      const res = await fetch(`/api/admin/users/${user.userId}`, { method: 'PATCH', headers: { 'Content-Type': 'application/json' }, credentials: 'include', body: JSON.stringify({ active: !user.active }) });
      if (res.ok) { fetchUsers(); if (onRefresh) onRefresh(); }
    } catch (_) { setError('Failed to update user'); }
  }
  const filteredUsers = (!searchQuery.trim() ? users : users.filter((u) => (u.username && u.username.toLowerCase().includes(searchQuery.toLowerCase())) || (u.roles || []).some((r) => r?.toLowerCase().includes(searchQuery.toLowerCase())) || (u.services || []).some((s) => s?.toLowerCase().includes(searchQuery.toLowerCase()))));
  useEffect(() => { setCurrentPage(1); }, [searchQuery]);
  if (loading) return <div className="card form-card" style={{ marginTop: '1.5rem' }}>Loading users…</div>;
  if (error) return <div className="card form-card" style={{ marginTop: '1.5rem', color: '#C04829' }}>{error}</div>;
  const totalPages = Math.ceil(filteredUsers.length / itemsPerPage);
  const startIndex = (currentPage - 1) * itemsPerPage;
  const paginatedUsers = filteredUsers.slice(startIndex, startIndex + itemsPerPage);
  return (
    <div className="card form-card" style={{ marginTop: '1.5rem' }}>
      <div style={{ marginBottom: '1rem' }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '0.5rem' }}>
          <div><h2 style={{ fontSize: '1.25rem', margin: 0 }}>Manage Users</h2><p style={{ margin: '0.5rem 0 0 0', fontSize: '0.875rem', color: 'var(--muted)' }}>Showing {filteredUsers.length > 0 ? `${startIndex + 1}-${Math.min(startIndex + itemsPerPage, filteredUsers.length)}` : '0'} of {filteredUsers.length} user(s)</p></div>
          <input type="text" placeholder="Search users..." value={searchQuery} onChange={(e) => setSearchQuery(e.target.value)} style={{ padding: '0.35rem 0.75rem', fontSize: '0.875rem', background: '#f0f2f5', border: '1px solid #ADC7DC', borderRadius: '4px', color: '#1a1d21', minWidth: '200px' }} />
        </div>
      </div>
      {filteredUsers.length === 0 ? <div style={{ padding: '2rem', textAlign: 'center', color: '#7C7E7F' }}>{searchQuery ? 'No users match your search.' : 'No users found.'}</div> : (
        <>
          <div style={{ overflowX: 'auto' }}>
            <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: '0.875rem' }}>
              <thead><tr style={{ borderBottom: '2px solid #00205B' }}><th style={{ padding: '0.5rem', textAlign: 'left' }}>Username</th><th style={{ padding: '0.5rem', textAlign: 'left' }}>Active</th><th style={{ padding: '0.5rem', textAlign: 'left' }}>Roles</th><th style={{ padding: '0.5rem', textAlign: 'left' }}>Services</th><th style={{ padding: '0.5rem', textAlign: 'left' }}>Actions</th></tr></thead>
              <tbody>{paginatedUsers.map((u) => u?.userId ? (<tr key={u.userId} style={{ borderBottom: '1px solid #00205B' }}><td style={{ padding: '0.5rem' }}>{u.username || '—'}</td><td style={{ padding: '0.5rem' }}><button type="button" onClick={() => handleToggleActive(u)} style={{ padding: '0.25rem 0.5rem', fontSize: '0.75rem', background: u.active ? '#005B50' : '#C04829', color: '#fff', border: 'none', borderRadius: '4px', cursor: 'pointer' }}>{u.active ? 'Active' : 'Inactive'}</button></td><td style={{ padding: '0.5rem' }}>{(u.roles || []).join(', ') || '—'}</td><td style={{ padding: '0.5rem' }}>{(u.services || []).filter((s) => !HIDDEN_LEGACY_SERVICES.has(s)).join(', ') || '—'}</td><td style={{ padding: '0.5rem' }}><button type="button" onClick={() => handleEdit(u)} style={{ padding: '0.25rem 0.5rem', fontSize: '0.75rem', background: '#0A509E', color: '#fff', border: 'none', borderRadius: '4px', cursor: 'pointer' }}>Edit</button></td></tr>) : null)}</tbody>
            </table>
          </div>
          {totalPages > 1 && <div style={{ display: 'flex', justifyContent: 'center', alignItems: 'center', gap: '0.5rem', marginTop: '1rem', paddingTop: '1rem', borderTop: '1px solid #00205B' }}><button type="button" onClick={() => setCurrentPage((p) => Math.max(1, p - 1))} disabled={currentPage === 1} style={{ padding: '0.35rem 0.75rem', fontSize: '0.875rem', background: currentPage === 1 ? '#7C7E7F' : '#00205B', color: '#fff', border: 'none', borderRadius: '4px', cursor: currentPage === 1 ? 'not-allowed' : 'pointer' }}>Previous</button><span style={{ fontSize: '0.875rem', color: '#7C7E7F' }}>Page {currentPage} of {totalPages}</span><button type="button" onClick={() => setCurrentPage((p) => Math.min(totalPages, p + 1))} disabled={currentPage === totalPages} style={{ padding: '0.35rem 0.75rem', fontSize: '0.875rem', background: currentPage === totalPages ? '#7C7E7F' : '#00205B', color: '#fff', border: 'none', borderRadius: '4px', cursor: currentPage === totalPages ? 'not-allowed' : 'pointer' }}>Next</button></div>}
        </>
      )}
      {editingUser && (
        <div style={{ position: 'fixed', top: 0, left: 0, right: 0, bottom: 0, background: 'rgba(0,0,0,0.5)', display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 1000 }}>
          <div className="card form-card" style={{ maxWidth: '600px', width: '90%', maxHeight: '90vh', overflowY: 'auto' }}>
            <h2 style={{ fontSize: '1.25rem', marginBottom: '1rem' }}>Edit User: {editingUser.username}</h2>
            <div className="form-row"><label className="checkbox-label"><input type="checkbox" checked={editForm.active} onChange={(e) => setEditForm((prev) => ({ ...prev, active: e.target.checked }))} disabled={saving} /><span>Active (can sign in)</span></label></div>
            <div className="form-row"><label><span>Reset Password (leave blank to keep current)</span><input type="password" value={editForm.password} onChange={(e) => setEditForm((prev) => ({ ...prev, password: e.target.value }))} placeholder="New password" disabled={saving} /></label></div>
            <div className="form-row"><span className="label-span">Roles</span><div className="checkbox-group">{ROLE_OPTIONS.map((r) => <label key={r.id} className="checkbox-label"><input type="checkbox" checked={editForm.roleNames.includes(r.id)} onChange={() => toggleRole(r.id)} disabled={saving} /><span>{r.label}</span></label>)}</div></div>
            <div className="form-row"><span className="label-span">Service Access</span><div className="checkbox-group">{(() => { const staticIds = new Set(SERVICE_OPTIONS.map((s) => s.id)); const fromUser = (editingUser?.services || []).filter((id) => id && !HIDDEN_LEGACY_SERVICES.has(id) && !staticIds.has(id)); const extraOptions = fromUser.map((id) => ({ id, label: SERVICE_LABELS_JOBS[id] || id })); return [...SERVICE_OPTIONS, ...extraOptions].map((s) => <label key={s.id} className="checkbox-label"><input type="checkbox" checked={editForm.serviceNames.includes(s.id)} onChange={() => toggleService(s.id)} disabled={saving} /><span>{s.label}</span></label>); })()}</div></div>
            {saveError && <div style={{ marginTop: '1rem', padding: '0.75rem', color: '#C04829', background: 'rgba(192, 72, 41, 0.12)', border: '1px solid #C04829', borderRadius: '6px' }}>{saveError}</div>}
            <div style={{ marginTop: '1rem', display: 'flex', gap: '0.5rem' }}><button type="button" onClick={handleSave} disabled={saving} style={{ flex: 1 }}>{saving ? 'Saving…' : 'Save'}</button><button type="button" onClick={() => setEditingUser(null)} disabled={saving} style={{ flex: 1 }}>Cancel</button></div>
          </div>
        </div>
      )}
    </div>
  );
}

export function JobsTab({ isAdmin = false }) {
  const [jobs, setJobs] = useState([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(null);
  const [selectedJob, setSelectedJob] = useState(null);
  const [jobDetail, setJobDetail] = useState(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [startDate, setStartDate] = useState('');
  const [endDate, setEndDate] = useState('');
  useEffect(() => { fetchJobs(); }, [isAdmin]);
  async function fetchJobs() {
    setLoading(true); setError(null);
    try {
      const params = new URLSearchParams();
      if (startDate) params.append('startDate', startDate);
      if (endDate) params.append('endDate', endDate);
      const qs = params.toString() ? `?${params.toString()}` : '';
      const url = isAdmin ? `/api/admin/jobs${qs}` : `/api/jobs/mine${qs}`;
      const res = await fetch(url, { credentials: 'include' });
      const data = await res.json().catch(() => ({}));
      if (res.ok) setJobs(Array.isArray(data) ? data : (Array.isArray(data.jobs) ? data.jobs : []));
      else setError(data.error || 'Failed to load jobs');
    } catch (e) { setError('Error: ' + e.message); } finally { setLoading(false); }
  }
  async function fetchJobDetail(jobId) {
    if (jobId && jobId.startsWith('historical_')) {
      const job = jobs.find((j) => j.jobId === jobId);
      if (job) { setSelectedJob(jobId); setJobDetail(job); }
      return;
    }
    setSelectedJob(jobId); setDetailLoading(true); setJobDetail(null);
    try {
      const url = isAdmin ? `/api/admin/jobs/${jobId}` : `/api/jobs/${jobId}`;
      const res = await fetch(url, { credentials: 'include' });
      if (res.ok) setJobDetail(await res.json());
      else setJobDetail({ error: 'Failed to load job details' });
    } catch (e) { setJobDetail({ error: 'Error: ' + e.message }); } finally { setDetailLoading(false); }
  }
  function clearDateFilter() { setStartDate(''); setEndDate(''); setTimeout(() => fetchJobs(), 0); }
  if (loading) return <div className="card form-card" style={{ marginTop: '1.5rem' }}>Loading jobs…</div>;
  if (error) return <div className="card form-card" style={{ marginTop: '1.5rem', color: '#C04829' }}>{error}</div>;
  const isHistoricalView = startDate || endDate;
  return (
    <div className="card form-card" style={{ marginTop: '1.5rem' }}>
      <div style={{ marginBottom: '1rem' }}><h2 style={{ fontSize: '1.25rem', margin: 0 }}>Job History</h2><p style={{ margin: '0.5rem 0 0 0', fontSize: '0.875rem', color: 'var(--muted)' }}>{isHistoricalView ? `Historical jobs from database${startDate && endDate ? ` (${startDate} to ${endDate})` : startDate ? ` (from ${startDate})` : ` (until ${endDate})`}${isAdmin ? '' : ' — your jobs only'}` : isAdmin ? 'Current session jobs (all users, in memory). Use date filters to view historical jobs.' : 'Your current session jobs (in memory). Use date filters to view your historical jobs.'}</p></div>
      <div style={{ marginBottom: '1rem', display: 'flex', gap: '1rem', alignItems: 'flex-end', flexWrap: 'wrap' }}>
        <label style={{ display: 'flex', flexDirection: 'column', gap: '0.35rem', fontSize: '0.8rem', color: '#7C7E7F', textTransform: 'uppercase' }}><span>Start Date</span><input type="date" value={startDate} onChange={(e) => setStartDate(e.target.value)} style={{ padding: '0.5rem 0.75rem', background: '#fff', border: '1px solid #ADC7DC', borderRadius: '6px', color: '#1a1d21', fontSize: '0.875rem' }} /></label>
        <label style={{ display: 'flex', flexDirection: 'column', gap: '0.35rem', fontSize: '0.8rem', color: '#7C7E7F', textTransform: 'uppercase' }}><span>End Date</span><input type="date" value={endDate} onChange={(e) => setEndDate(e.target.value)} style={{ padding: '0.5rem 0.75rem', background: '#fff', border: '1px solid #ADC7DC', borderRadius: '6px', color: '#1a1d21', fontSize: '0.875rem' }} /></label>
        <button type="button" onClick={fetchJobs} style={{ padding: '0.5rem 1rem', background: '#00205B', color: '#fff', border: 'none', borderRadius: '6px', fontWeight: 600, fontSize: '0.875rem', cursor: 'pointer', height: 'fit-content' }}>Filter</button>
        {isHistoricalView && <button type="button" onClick={clearDateFilter} style={{ padding: '0.5rem 1rem', background: '#7C7E7F', color: '#fff', border: 'none', borderRadius: '6px', fontWeight: 600, fontSize: '0.875rem', cursor: 'pointer', height: 'fit-content' }}>Show Current Session</button>}
      </div>
      {jobs.length === 0 ? <div style={{ padding: '2rem', textAlign: 'center', color: '#7C7E7F' }}>No jobs yet.</div> : (
        <div style={{ overflowX: 'auto' }}>
          <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: '0.875rem' }}>
            <thead><tr style={{ borderBottom: '2px solid #00205B' }}><th style={{ padding: '0.5rem', textAlign: 'left' }}>Job ID</th>{isAdmin && <th style={{ padding: '0.5rem', textAlign: 'left' }}>User</th>}<th style={{ padding: '0.5rem', textAlign: 'left' }}>Service</th><th style={{ padding: '0.5rem', textAlign: 'left' }}>Status</th><th style={{ padding: '0.5rem', textAlign: 'left' }}>Created</th><th style={{ padding: '0.5rem', textAlign: 'left' }}>Logs</th></tr></thead>
            <tbody>{jobs.map((j) => <tr key={j.jobId} style={{ borderBottom: '1px solid #00205B' }}><td style={{ padding: '0.5rem', fontFamily: 'monospace', fontSize: '0.8rem' }}>{j.jobId}</td>{isAdmin && <td style={{ padding: '0.5rem' }}>{j.username || '—'}</td>}<td style={{ padding: '0.5rem' }}>{SERVICE_LABELS_JOBS[j.serviceName] || j.serviceName}</td><td style={{ padding: '0.5rem' }}><span style={{ padding: '0.2rem 0.5rem', borderRadius: '4px', fontSize: '0.8rem', fontWeight: 500, ...(j.status === 'completed' ? { background: 'rgba(0, 91, 80, 0.15)', color: '#005B50' } : {}), ...(j.status === 'failed' ? { background: 'rgba(192, 72, 41, 0.15)', color: '#C04829' } : {}), ...(j.status === 'running' ? { background: 'rgba(0, 32, 91, 0.15)', color: '#0A509E' } : {}), ...(j.status === 'pending' ? { background: 'rgba(233, 161, 57, 0.2)', color: '#b8720e' } : {}) }}>{j.status}</span></td><td style={{ padding: '0.5rem', fontSize: '0.8rem', color: '#7C7E7F' }}>{formatJobTimestamp(j.createdAt)}</td><td style={{ padding: '0.5rem' }}><button type="button" onClick={() => fetchJobDetail(j.jobId)} style={{ padding: '0.25rem 0.5rem', fontSize: '0.75rem', background: '#00205B', color: '#fff', border: 'none', borderRadius: '4px', cursor: 'pointer' }}>View logs</button></td></tr>)}</tbody>
          </table>
        </div>
      )}
      {selectedJob && <div style={{ marginTop: '1.5rem', padding: '1rem', background: '#f5f6f7', border: '1px solid #ADC7DC', borderRadius: '8px' }}><h3 style={{ margin: '0 0 0.75rem', fontSize: '1rem' }}>Job details: {selectedJob}</h3>{detailLoading ? <p style={{ color: '#7C7E7F' }}>Loading…</p> : jobDetail?.error ? <p style={{ color: '#C04829' }}>{jobDetail.error}</p> : jobDetail ? <div style={{ fontSize: '0.875rem', fontFamily: 'monospace', whiteSpace: 'pre-wrap', wordBreak: 'break-word' }}><div style={{ marginBottom: '0.5rem' }}><strong>Status:</strong> {jobDetail.status}</div>{jobDetail.error && <div style={{ marginBottom: '0.5rem', color: '#C04829' }}><strong>Error:</strong> {jobDetail.error}</div>}{jobDetail.isHistorical && jobDetail.files?.length > 0 && <div style={{ marginTop: '0.5rem' }}><strong>Files processed:</strong>{jobDetail.files.map((f, i) => <div key={i} style={{ marginLeft: '1rem', marginTop: '0.25rem' }}>{f.filename} ({f.status}) {f.filesize ? `(${(f.filesize / 1024).toFixed(1)} KB)` : ''}</div>)}</div>}{!jobDetail.isHistorical && (jobDetail.outputFiles || jobDetail.files)?.length > 0 && <div style={{ marginTop: '0.5rem' }}><strong>Output:</strong>{(jobDetail.outputFiles || []).map((f, i) => { const content = f.content || ''; const str = f.type === 'text' || f.type === 'message' ? (content.length > 500 ? content.substring(0, 500) + '…' : content) : JSON.stringify(f); return <div key={i} style={{ marginLeft: '1rem', marginTop: '0.25rem' }}>{str}</div>; })}</div>}<div style={{ marginTop: '0.5rem', color: '#7C7E7F' }}><strong>Created:</strong> {formatJobTimestamp(jobDetail.createdAt)}{jobDetail.completedAt && <><br /><strong>Completed:</strong> {formatJobTimestamp(jobDetail.completedAt)}</>}</div></div> : null}<button type="button" onClick={() => { setSelectedJob(null); setJobDetail(null); }} style={{ marginTop: '0.75rem', padding: '0.35rem 0.75rem' }}>Close</button></div>}
      <button type="button" onClick={fetchJobs} style={{ marginTop: '1rem', padding: '0.35rem 0.75rem', fontSize: '0.875rem' }}>Refresh</button>
    </div>
  );
}

export function DownloadsTab({ refreshKey }) {
  const [data, setData] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(null);
  const [selectedFiles, setSelectedFiles] = useState(new Set());
  const [deleting, setDeleting] = useState(false);
  const [searchQuery, setSearchQuery] = useState('');
  const [sortBy, setSortBy] = useState('date-desc');
  const [currentPage, setCurrentPage] = useState(1);
  const itemsPerPage = 15;
  useEffect(() => {
    let cancelled = false;
    let interval;
    // Tolerate transient poll failures: keep showing the last good data and only
    // surface an error once we've missed `FAILURE_THRESHOLD` consecutive polls.
    // A single blip during a long-running tagging job used to leave "Failed to
    // fetch" on screen until the next poll succeeded.
    const FAILURE_THRESHOLD = 3;
    let consecutiveFailures = 0;
    async function fetchDownloads() {
      try {
        const res = await fetch('/api/downloads', { credentials: 'include' });
        if (cancelled) return;
        if (res.ok) {
          const json = await res.json();
          consecutiveFailures = 0;
          setData(json);
          setError(null);
          setSelectedFiles((prev) => {
            const newSet = new Set();
            const allFiles = getAllFilesFromData(json);
            prev.forEach((key) => { if (allFiles.has(key)) newSet.add(key); });
            return newSet;
          });
        } else {
          consecutiveFailures++;
          if (consecutiveFailures >= FAILURE_THRESHOLD) setError('Failed to load downloads');
        }
      } catch (e) {
        if (cancelled) return;
        consecutiveFailures++;
        if (consecutiveFailures >= FAILURE_THRESHOLD) setError('Error: ' + e.message);
      } finally { if (!cancelled) setLoading(false); }
    }
    fetchDownloads();
    interval = setInterval(fetchDownloads, 5000);
    return () => { cancelled = true; if (interval) clearInterval(interval); };
  }, [refreshKey]);
  function getAllFilesFromData(d) {
    if (!d?.byService) return new Set();
    const fileSet = new Set();
    Object.entries(d.byService).forEach(([serviceId, serviceData]) => {
      if (!serviceData) return;
      if (Array.isArray(serviceData.files)) serviceData.files.forEach((f) => f?.fileName && fileSet.add(JSON.stringify({ serviceId, fileName: f.fileName, projectName: null })));
      else Object.entries(serviceData).forEach(([projectName, projectData]) => {
        const pn = normalizeProjectNameForDisplay(serviceId, projectName);
        projectData?.files?.forEach((f) => f?.fileName && fileSet.add(JSON.stringify({ serviceId, fileName: f.fileName, projectName: pn })));
      });
    });
    return fileSet;
  }
  function toggleFileSelection(fileKey) { setSelectedFiles((prev) => { const s = new Set(prev); if (s.has(fileKey)) s.delete(fileKey); else s.add(fileKey); return s; }); }
  function findFileInData(d, serviceId, fileName, projectName) {
    let serviceData = d?.byService?.[serviceId];
    if (!serviceData && serviceId === 'getSearchablePDF') {
      serviceData = d?.byService?.uploadSearchablePDF;
    }
    if (!serviceData) return null;
    if (Array.isArray(serviceData.files)) return serviceData.files.find((f) => f.fileName === fileName);
    const bucket = projectBucketKey(serviceId, projectName);
    if (bucket && serviceData[bucket]) return serviceData[bucket].files?.find((f) => f.fileName === fileName);
    return null;
  }
  function getSubdirForService(serviceId) {
    if (serviceId === 'mathpixJsonService' || serviceId === 'getLayoutJson' || serviceId === 'enhanceLayoutJsonWithMathpixIfPossible') return 'layoutJson';
    if (serviceId === 'getSearchablePDF' || serviceId === 'uploadSearchablePDF' || serviceId === 'taggingPdf') return 'searchablePDF';
    if (serviceId === 'exportPageText') return 'pageText';
    if (serviceId === 'generateAccessibilityReport') return 'accessibilityReports';
    if (serviceId === 'detectDigitalBorn') return 'digitalBornReports';
    if (serviceId === 'getAzureSearchablePDF') return 'AzureSearchablePDF';
    if (serviceId === 'getOCR') return 'json';
    return null;
  }
  async function handleBatchDownload() {
    const files = Array.from(selectedFiles).map((key) => JSON.parse(key));
    if (files.length === 1) { const fileInfo = files[0]; const file = findFileInData(data, fileInfo.serviceId, fileInfo.fileName, fileInfo.projectName); if (file?.downloadUrl) { const link = document.createElement('a'); link.href = file.downloadUrl; link.download = file.fileName; document.body.appendChild(link); link.click(); document.body.removeChild(link); } return; }
    try {
      const fileList = files.map((fileInfo) => ({ fileName: fileInfo.fileName, projectName: fileInfo.projectName || null, subdir: getSubdirForService(fileInfo.serviceId) }));
      const res = await fetch('/api/downloads/batch', { method: 'POST', headers: { 'Content-Type': 'application/json' }, credentials: 'include', body: JSON.stringify({ files: fileList }) });
      if (res.ok) { const blob = await res.blob(); const url = window.URL.createObjectURL(blob); const link = document.createElement('a'); link.href = url; link.download = 'downloads.zip'; document.body.appendChild(link); link.click(); document.body.removeChild(link); window.URL.revokeObjectURL(url); } else alert('Failed to download files. Please try again.');
    } catch (e) { alert('Error downloading files: ' + e.message); }
  }
  async function handleBatchDelete() {
    if (!confirm(`Delete ${selectedFiles.size} selected file(s)?`)) return;
    setDeleting(true);
    try {
      const files = Array.from(selectedFiles).map((key) => { const fileInfo = JSON.parse(key); return { fileName: fileInfo.fileName, projectName: fileInfo.projectName || null, subdir: getSubdirForService(fileInfo.serviceId) }; });
      const res = await fetch('/api/downloads', { method: 'DELETE', headers: { 'Content-Type': 'application/json' }, credentials: 'include', body: JSON.stringify({ files }) });
      const result = await res.json().catch(() => ({}));
      if (res.ok) setSelectedFiles(new Set()); else alert(result.error || 'Failed to delete files');
    } catch (e) { alert('Error: ' + e.message); } finally { setDeleting(false); }
  }
  function flattenFiles(d) {
    if (!d?.byService) return [];
    const files = [];
    Object.entries(d.byService).forEach(([rawServiceId, serviceData]) => {
      if (!serviceData) return;
      const serviceId = normalizeServiceIdForDisplay(rawServiceId);
      if (Array.isArray(serviceData.files)) serviceData.files.forEach((f) => f?.fileName && files.push({ ...f, serviceId, projectName: null, serviceLabel: SERVICE_LABELS[serviceId] || serviceId, fileKey: JSON.stringify({ serviceId, fileName: f.fileName, projectName: null }) }));
      else Object.entries(serviceData).forEach(([projectName, projectData]) => {
        const pn = normalizeProjectNameForDisplay(serviceId, projectName);
        projectData?.files?.forEach((f) => f?.fileName && files.push({
          ...f,
          serviceId,
          projectName: pn,
          serviceLabel: SERVICE_LABELS[serviceId] || serviceId,
          fileKey: JSON.stringify({ serviceId, fileName: f.fileName, projectName: pn }),
        }));
      });
    });
    return files;
  }
  const allFilesFlat = data ? flattenFiles(data) : [];
  const searchedFiles = !searchQuery.trim()
    ? allFilesFlat
    : allFilesFlat.filter((f) =>
        (f.fileName && f.fileName.toLowerCase().includes(searchQuery.toLowerCase()))
        || (f.projectName && f.projectName.toLowerCase().includes(searchQuery.toLowerCase()))
        || (f.serviceLabel && f.serviceLabel.toLowerCase().includes(searchQuery.toLowerCase()))
        || (f.generatedDate && f.generatedDate.includes(searchQuery.toLowerCase())),
      );
  const filteredFiles = sortFileEntries(searchedFiles, sortBy);
  useEffect(() => { setCurrentPage(1); }, [searchQuery, sortBy]);
  if (loading && !data) return <div className="card form-card" style={{ marginTop: '1.5rem' }}>Loading downloads…</div>;
  if (error) return <div className="card form-card" style={{ marginTop: '1.5rem', color: '#C04829' }}>{error}</div>;
  if (allFilesFlat.length === 0) return <div className="card form-card" style={{ marginTop: '1.5rem' }}>No downloads yet. Completed jobs will appear here.</div>;
  const totalPages = Math.ceil(filteredFiles.length / itemsPerPage);
  const startIndex = (currentPage - 1) * itemsPerPage;
  const paginatedFiles = filteredFiles.slice(startIndex, startIndex + itemsPerPage);
  const hasSelection = selectedFiles.size > 0;
  function toggleSelectAllFiltered() {
    const filteredKeys = new Set(paginatedFiles.map((f) => f.fileKey));
    const allFilteredSelected = paginatedFiles.every((f) => selectedFiles.has(f.fileKey));
    setSelectedFiles((prev) => { const newSet = new Set(prev); if (allFilteredSelected) filteredKeys.forEach((key) => newSet.delete(key)); else filteredKeys.forEach((key) => newSet.add(key)); return newSet; });
  }
  return (
    <div className="card form-card" style={{ marginTop: '1.5rem' }}>
      <div style={{ marginBottom: '1rem' }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '0.5rem' }}>
          <div><h2 style={{ fontSize: '1.25rem', margin: 0 }}>Downloads</h2><p style={{ margin: '0.5rem 0 0 0', fontSize: '0.875rem', color: 'var(--muted)' }}>Showing {filteredFiles.length > 0 ? `${startIndex + 1}-${Math.min(startIndex + itemsPerPage, filteredFiles.length)}` : '0'} of {filteredFiles.length} file(s). Refreshes every 5 seconds.</p></div>
          <div style={{ display: 'flex', gap: '0.5rem', alignItems: 'flex-end', flexWrap: 'wrap' }}>
            <input type="text" placeholder="Search files..." value={searchQuery} onChange={(e) => setSearchQuery(e.target.value)} style={{ padding: '0.35rem 0.75rem', fontSize: '0.875rem', background: '#f0f2f5', border: '1px solid #ADC7DC', borderRadius: '4px', color: '#1a1d21', minWidth: '200px' }} />
            <label style={{ display: 'flex', flexDirection: 'column', alignItems: 'flex-start', gap: '0.25rem', fontSize: '0.875rem', color: '#7C7E7F' }}>
              <span>Sort by</span>
              <select value={sortBy} onChange={(e) => setSortBy(e.target.value)} style={{ padding: '0.35rem 0.5rem', fontSize: '0.875rem', background: '#f0f2f5', border: '1px solid #ADC7DC', borderRadius: '4px', color: '#1a1d21' }}>
                {FILE_SORT_OPTIONS.map((opt) => <option key={opt.id} value={opt.id}>{opt.label}</option>)}
              </select>
            </label>
          </div>
        </div>
        {filteredFiles.length > 0 && <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '0.75rem', paddingLeft: 0 }}><label className="checkbox-label" style={{ fontSize: '0.875rem', whiteSpace: 'nowrap' }}><input type="checkbox" checked={paginatedFiles.length > 0 && paginatedFiles.every((f) => selectedFiles.has(f.fileKey))} onChange={toggleSelectAllFiltered} /><span>Select Page</span></label>{hasSelection && <div style={{ display: 'flex', gap: '0.5rem', alignItems: 'center' }}><button type="button" onClick={handleBatchDownload} disabled={deleting} style={{ padding: '0.35rem 0.75rem', fontSize: '0.875rem', background: '#0A509E', color: '#fff', border: 'none', borderRadius: '4px', cursor: 'pointer' }}>Download Selected ({selectedFiles.size})</button><button type="button" onClick={handleBatchDelete} disabled={deleting} style={{ padding: '0.35rem 0.75rem', fontSize: '0.875rem', background: '#C04829', color: '#fff', border: 'none', borderRadius: '4px', cursor: 'pointer' }}>{deleting ? 'Deleting…' : `Delete Selected (${selectedFiles.size})`}</button></div>}</div>}
      </div>
      {filteredFiles.length === 0 ? <div style={{ padding: '2rem', textAlign: 'center', color: '#7C7E7F' }}>{searchQuery ? 'No files match your search.' : 'No downloads yet. Completed jobs will appear here.'}</div> : (<><div style={{ marginBottom: '1rem' }}>{paginatedFiles.map((f) => { const isSelected = selectedFiles.has(f.fileKey); return <label key={f.fileKey} className={`checkbox-label download-file-label${isSelected ? ' download-file-label--selected' : ''}`} style={{ background: isSelected ? 'rgba(0, 32, 91, 0.08)' : 'transparent' }}><input type="checkbox" checked={isSelected} onChange={() => toggleFileSelection(f.fileKey)} /><span className="download-file-label-text"><span style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', flexWrap: 'wrap' }}><a href={f.downloadUrl} download={f.fileName} onClick={(e) => e.stopPropagation()} style={{ color: '#0A509E', textDecoration: 'underline' }}>{f.fileName}</a><span style={{ fontSize: '0.8rem', color: '#666' }}>{f.serviceLabel}</span>{f.projectName && <span style={{ fontSize: '0.8rem', color: '#666' }}>• Project: {f.projectName}</span>}{f.generatedDate && <span style={{ fontSize: '0.8rem', color: '#7C7E7F' }}>({f.generatedDate})</span>}</span></span></label>; })}</div>{totalPages > 1 && <div style={{ display: 'flex', justifyContent: 'center', alignItems: 'center', gap: '0.5rem', marginTop: '1rem', paddingTop: '1rem', borderTop: '1px solid #00205B' }}><button type="button" onClick={() => setCurrentPage((p) => Math.max(1, p - 1))} disabled={currentPage === 1} style={{ padding: '0.35rem 0.75rem', fontSize: '0.875rem', background: currentPage === 1 ? '#7C7E7F' : '#00205B', color: '#fff', border: 'none', borderRadius: '4px', cursor: currentPage === 1 ? 'not-allowed' : 'pointer' }}>Previous</button><span style={{ fontSize: '0.875rem', color: '#7C7E7F' }}>Page {currentPage} of {totalPages}</span><button type="button" onClick={() => setCurrentPage((p) => Math.min(totalPages, p + 1))} disabled={currentPage === totalPages} style={{ padding: '0.35rem 0.75rem', fontSize: '0.875rem', background: currentPage === totalPages ? '#7C7E7F' : '#00205B', color: '#fff', border: 'none', borderRadius: '4px', cursor: currentPage === totalPages ? 'not-allowed' : 'pointer' }}>Next</button></div>}</>)}
    </div>
  );
}

export function IcrForm({ user, displayServiceIds, altTextConfig, onRefreshDownloads }) {
  const [project, setProject] = useState('');
  const [serviceId, setServiceId] = useState('getOCR');
  const [file, setFile] = useState(null);
  const [files, setFiles] = useState([]);
  const [mathpixPages, setMathpixPages] = useState('');
  const [enhanceMode, setEnhanceMode] = useState('upload'); // 'upload' | 'project' — default: upload
  const [layoutJsonMode, setLayoutJsonMode] = useState('upload'); // 'upload' | 'project' — default: upload
  const [taggingMode, setTaggingMode] = useState('upload'); // 'upload' | 'project' — default: upload
  const [pageTextMode, setPageTextMode] = useState('upload'); // 'upload' | 'project' — default: upload
  const [detectDigitalBornMode, setDetectDigitalBornMode] = useState('upload'); // 'upload' | 'project' — default: upload
  const [auraSearchablePdfMode, setAuraSearchablePdfMode] = useState('upload'); // 'upload' | 'project' — default: upload
  const [accessibilityReportMode, setAccessibilityReportMode] = useState('upload'); // 'upload' | 'project' — default: upload
  const [pipelineMode, setPipelineMode] = useState('upload');
  const [pipelineSteps, setPipelineSteps] = useState(() => ({ ...DEFAULT_PIPELINE_STEPS }));
  const [ocrDigitalBorn, setOcrDigitalBorn] = useState(false);
  const [forceRefresh, setForceRefresh] = useState(false);
  const [enableFormulas, setEnableFormulas] = useState(false);
  const [enableAltText, setEnableAltText] = useState(false);
  const [pageTextFigureMode, setPageTextFigureMode] = useState('withAltText'); // 'withAltText' | 'textOnly'
  const [enableAccessiblePdf, setEnableAccessiblePdf] = useState(false);
  const [altTextProvider, setAltTextProvider] = useState('');
  const [altTextModel, setAltTextModel] = useState('');
  const [loading, setLoading] = useState(false);
  const [result, setResult] = useState('');
  const userServices = Array.isArray(user?.services) ? user.services : null;
  const serviceIdsFromStatic = new Set(SERVICES.map((s) => s.id));
  const displaySet = Array.isArray(displayServiceIds) && displayServiceIds.length > 0
    ? new Set(displayServiceIds)
    : null;
  const fromStatic = SERVICES.filter((s) => {
    if (displaySet && !displaySet.has(s.id)) return false;
    if (!userServices || userServices.length === 0) return true;
    if (s.id === 'getSearchablePDF') {
      return userServices.includes('getSearchablePDF') || userServices.includes('uploadSearchablePDF');
    }
    if (s.id === 'generateAccessibilityReport') {
      return userServices.includes('generateAccessibilityReport') || userServices.includes('taggingPdf');
    }
    if (s.id === 'exportPageText') {
      return userServices.includes('exportPageText') || userServices.includes('taggingPdf');
    }
    return userServices.includes(s.id);
  });
  const fromApiOnly = userServices && userServices.length > 0
    ? userServices
        .filter((id) => id && !HIDDEN_LEGACY_SERVICES.has(id) && !serviceIdsFromStatic.has(id))
        .map((id) => ({ id, label: SERVICE_LABELS_JOBS[id] || id, needsProject: false, needsFile: true, needsMultipleFiles: true }))
    : [];
  const availableServices = [...fromStatic, ...fromApiOnly];
  const selectedPipelineStepIds = PIPELINE_STEPS.filter((s) => pipelineSteps[s.id]).map((s) => s.id);
  const showOcrDigitalBornOption = pipelineSteps.detectDigitalBorn || pipelineSteps.getSearchablePDF;
  const altTextProviders = Array.isArray(altTextConfig?.providers) ? altTextConfig.providers : [];
  const anyAltTextConfigured = !!altTextConfig?.anyConfigured;
  const selectedAltProvider = altTextProviders.find((p) => p.id === altTextProvider)
    || altTextProviders.find((p) => p.id === altTextConfig?.defaultProvider)
    || altTextProviders[0]
    || null;
  const altModelOptions = (() => {
    if (!selectedAltProvider) return [];
    const suggested = Array.isArray(selectedAltProvider.suggestedModels) ? selectedAltProvider.suggestedModels : [];
    const def = selectedAltProvider.defaultModel;
    const set = new Set(suggested);
    if (def) set.add(def);
    return Array.from(set);
  })();
  useEffect(() => {
    if (!altTextConfig) return;
    if (!altTextProvider && altTextConfig.defaultProvider) {
      setAltTextProvider(altTextConfig.defaultProvider);
    }
  }, [altTextConfig, altTextProvider]);
  useEffect(() => {
    if (!selectedAltProvider) return;
    const def = selectedAltProvider.defaultModel || '';
    const suggested = Array.isArray(selectedAltProvider.suggestedModels)
      ? selectedAltProvider.suggestedModels : [];
    const allowed = new Set(suggested);
    if (def) allowed.add(def);
    if (!altTextModel || (allowed.size > 0 && !allowed.has(altTextModel))) {
      setAltTextModel(def);
    }
  }, [selectedAltProvider, altTextModel]);
  const selected = availableServices.find((s) => s.id === serviceId) || availableServices[0];
  useEffect(() => { if (availableServices.length > 0 && !availableServices.some((s) => s.id === serviceId)) setServiceId(availableServices[0].id); }, [availableServices, serviceId]);
  if (!selected || availableServices.length === 0) return <div className="card form-card"><p className="form-intro">This account has no services assigned yet. Please ask an admin to grant service access, then sign out/in.</p></div>;
  async function handleSubmit(e) {
    e.preventDefault();
    if (selected.id === 'enhanceLayoutJsonWithMathpixIfPossible') {
      if (enhanceMode === 'project' && !project.trim()) return;
      if (enhanceMode === 'upload' && files.length === 0) return;
    } else if (selected.id === 'getLayoutJson') {
      if (layoutJsonMode === 'project' && !project.trim()) return;
      if (layoutJsonMode === 'upload' && files.length === 0) return;
    } else if (selected.id === 'taggingPdf') {
      if (taggingMode === 'project' && !project.trim()) return;
      if (taggingMode === 'upload' && files.length === 0) return;
    } else if (selected.id === 'exportPageText') {
      if (pageTextMode === 'project' && !project.trim()) return;
      if (pageTextMode === 'upload' && files.length === 0) return;
    } else if (selected.id === 'detectDigitalBorn') {
      if (detectDigitalBornMode === 'project' && !project.trim()) return;
      if (detectDigitalBornMode === 'upload' && files.length === 0) return;
    } else if (selected.id === 'getSearchablePDF') {
      if (auraSearchablePdfMode === 'project' && !project.trim()) return;
      if (auraSearchablePdfMode === 'upload' && files.length === 0) return;
    } else if (selected.id === 'generateAccessibilityReport') {
      if (accessibilityReportMode === 'project' && !project.trim()) return;
      if (accessibilityReportMode === 'upload' && files.length === 0) return;
    } else if (selected.id === 'runPipeline') {
      if (selectedPipelineStepIds.length === 0) return;
      if (pipelineMode === 'project' && !project.trim()) return;
      if (pipelineMode === 'upload' && files.length === 0) return;
    } else {
      if (selected.needsFile && selected.needsMultipleFiles && files.length === 0) return;
      if (selected.needsFile && !selected.needsMultipleFiles && !file) return;
      if (selected.needsProject && !project.trim()) return;
    }
    setLoading(true); setResult('');
    try {
      if (selected.id === 'mathpixJsonService') {
        const form = new FormData(); form.append('file', file); if (mathpixPages.trim()) form.append('pages', mathpixPages.trim());
        const res = await fetch('/api/mathpix/pdf', { method: 'POST', body: form, credentials: 'include' });
        const data = await res.json().catch(() => ({}));
        if (res.ok) { const filesList = Array.isArray(data.files) ? data.files.join(', ') : ''; setResult(filesList && data.layoutJsonDir ? `Mathpix JSON generated in layoutJson: ${filesList}` : data.message || 'Mathpix processing completed.'); if (onRefreshDownloads) onRefreshDownloads(); } else setResult(data.error || 'Mathpix processing failed');
        return;
      }
      if (selected.id === 'enhanceLayoutJsonWithMathpixIfPossible' || selected.id === 'getLayoutJson' || selected.id === 'taggingPdf' || selected.id === 'exportPageText' || selected.id === 'detectDigitalBorn' || selected.id === 'getSearchablePDF' || selected.id === 'generateAccessibilityReport' || selected.id === 'runPipeline') {
        const form = new FormData();
        form.append('serviceName', selected.id);
        if (selected.id === 'runPipeline') {
          form.append('pipelineServices', selectedPipelineStepIds.join(','));
          if (ocrDigitalBorn) form.append('ocrDigitalBorn', 'true');
          if (pipelineMode === 'project') {
            form.append('projectName', project.trim());
          } else {
            files.forEach((f) => form.append('files', f));
          }
        } else if (selected.id === 'enhanceLayoutJsonWithMathpixIfPossible') {
          if (enhanceMode === 'project') {
            form.append('projectName', project.trim());
          } else {
            files.forEach((f) => form.append('files', f));
          }
        } else if (selected.id === 'getLayoutJson') {
          if (layoutJsonMode === 'project') {
            form.append('projectName', project.trim());
          } else {
            files.forEach((f) => form.append('files', f));
          }
        } else if (selected.id === 'detectDigitalBorn') {
          if (detectDigitalBornMode === 'project') {
            form.append('projectName', project.trim());
          } else {
            files.forEach((f) => form.append('files', f));
          }
        } else if (selected.id === 'getSearchablePDF') {
          if (auraSearchablePdfMode === 'project') {
            form.append('projectName', project.trim());
          } else {
            files.forEach((f) => form.append('files', f));
          }
        } else if (selected.id === 'generateAccessibilityReport') {
          if (accessibilityReportMode === 'project') {
            form.append('projectName', project.trim());
          } else {
            files.forEach((f) => form.append('files', f));
          }
        } else if (selected.id === 'exportPageText') {
          if (pageTextMode === 'project') {
            form.append('projectName', project.trim());
          } else {
            files.forEach((f) => form.append('files', f));
          }
        } else {
          // taggingPdf: default upload mode
          if (taggingMode === 'project') {
            form.append('projectName', project.trim());
          } else {
            files.forEach((f) => form.append('files', f));
          }
        }
        if (forceRefresh) form.append('forceRefresh', 'true');
        if (enableFormulas && (selected.id === 'getLayoutJson' || selected.id === 'getSearchablePDF' || selected.id === 'taggingPdf' || selected.id === 'exportPageText' || selected.id === 'runPipeline')) {
          form.append('enableFormulas', 'true');
        }
        if (enableAltText && (selected.id === 'taggingPdf' || selected.id === 'exportPageText' || selected.id === 'runPipeline')) {
          form.append('enableAltText', 'true');
          if (altTextProvider) form.append('altTextProvider', altTextProvider);
          if (altTextModel) form.append('altTextModel', altTextModel);
        }
        if (selected.id === 'exportPageText') {
          form.append('pageTextFigureMode', pageTextFigureMode);
          if (enableAccessiblePdf) form.append('enableAccessiblePdf', 'true');
        }
        const res = await fetch('/api/jobs/submit', { method: 'POST', body: form, credentials: 'include' });
        const data = await res.json().catch(() => ({}));
        if (res.ok) {
          if (data.jobId) addPendingJob(data.jobId, selected.id);
          setResult((data.message || 'Job submitted. Results will appear in the Downloads tab when complete.')
            + ' You can log out — the job will keep running in the background.');
          if (onRefreshDownloads) onRefreshDownloads();
        } else {
          setResult(data.error || 'Submission failed');
        }
        return;
      }
      const form = new FormData();
      form.append('serviceName', selected.id);
      if (selected.needsProject && project.trim()) form.append('projectName', project.trim());
      if (selected.needsFile && selected.needsMultipleFiles) files.forEach((f) => form.append('files', f));
      else if (selected.needsFile && file) form.append('file', file);
      if (forceRefresh) form.append('forceRefresh', 'true');
      const res = await fetch('/api/jobs/submit', { method: 'POST', body: form, credentials: 'include' });
      const data = await res.json().catch(() => ({}));
      if (res.ok) {
        if (data.jobId) addPendingJob(data.jobId, selected.id);
        setResult((data.message || 'Job submitted. Results will appear in the Downloads tab when complete.')
          + ' You can log out — the job will keep running in the background.');
        if (onRefreshDownloads) onRefreshDownloads();
      } else setResult(data.error || 'Submission failed');
    } catch (err) {
      // A POST that throws (e.g. "TypeError: Failed to fetch") doesn't tell us
      // whether the server received the request. The async job may already be
      // running — direct the user to the Downloads tab so they don't think
      // tagging silently failed when in fact the tagged PDF will appear shortly.
      setResult('Network error during submission: ' + err.message
        + '. The job may still be running — check the Downloads tab in a minute.');
    } finally { setLoading(false); }
  }
  const needFile = selected.needsFile;
  const needProject = selected.needsProject;
  const needMultipleFiles = selected.needsMultipleFiles;
  const canRun = !loading && (
    serviceId === 'enhanceLayoutJsonWithMathpixIfPossible'
      ? (enhanceMode === 'project' ? project.trim().length > 0 : files.length > 0)
      : serviceId === 'getLayoutJson'
        ? (layoutJsonMode === 'project' ? project.trim().length > 0 : files.length > 0)
        : serviceId === 'taggingPdf'
        ? (taggingMode === 'project' ? project.trim().length > 0 : files.length > 0)
        : serviceId === 'exportPageText'
        ? (pageTextMode === 'project' ? project.trim().length > 0 : files.length > 0)
        : serviceId === 'detectDigitalBorn'
          ? (detectDigitalBornMode === 'project' ? project.trim().length > 0 : files.length > 0)
        : serviceId === 'getSearchablePDF'
          ? (auraSearchablePdfMode === 'project' ? project.trim().length > 0 : files.length > 0)
        : serviceId === 'generateAccessibilityReport'
          ? (accessibilityReportMode === 'project' ? project.trim().length > 0 : files.length > 0)
        : serviceId === 'runPipeline'
          ? (selectedPipelineStepIds.length > 0 && (pipelineMode === 'project' ? project.trim().length > 0 : files.length > 0))
        : ((needFile ? (needMultipleFiles ? files.length > 0 : !!file) : true) && (needProject ? project.trim().length > 0 : true))
  );
  return (
    <div className="card form-card">
      <p className="form-intro">Choose a service and provide required information. Click Run to submit the job.</p>
      <form onSubmit={handleSubmit}>
        <div className="form-row"><label className="service-label"><span>Service</span><select value={serviceId} onChange={(e) => { setServiceId(e.target.value); setFile(null); setFiles([]); setProject(''); setEnhanceMode('upload'); setLayoutJsonMode('upload'); setTaggingMode('upload'); setPageTextMode('upload'); setDetectDigitalBornMode('upload'); setAuraSearchablePdfMode('upload'); setAccessibilityReportMode('upload'); setPipelineMode('upload'); setPipelineSteps({ ...DEFAULT_PIPELINE_STEPS }); setOcrDigitalBorn(false); setForceRefresh(false); setEnableFormulas(false); setEnableAltText(false); setPageTextFigureMode('withAltText'); setEnableAccessiblePdf(false); }}>{availableServices.map((s) => <option key={s.id} value={s.id}>{s.label}</option>)}</select></label></div>
        {serviceId === 'getAzureSearchablePDF' && <div className="service-info" style={{ marginBottom: '1rem', padding: '0.75rem 1rem', background: 'rgba(0, 32, 91, 0.06)', border: '1px solid #ADC7DC', borderRadius: '6px', fontSize: '0.875rem', color: 'var(--text, #333)' }}><strong>How it works:</strong> For PDFs, the app removes the existing content (including any text layer and tags) and rebuilds the pages as images, then sends that to Azure to add a single new OCR layer. This avoids duplicate or repeating text. Image files (PNG, TIFF, JPEG) are sent as-is. Note: tagging and alternate text from the original PDF are not preserved in the output.</div>}
        {serviceId === 'runPipeline' && (
          <>
            <div className="form-row mode-options-row">
              <span className="label-span">Pipeline steps</span>
              <table className="mode-options-table">
                <tbody>
                  {PIPELINE_STEPS.map((step) => (
                    <tr
                      key={step.id}
                      className="mode-options-tr"
                      onClick={() => setPipelineSteps((prev) => ({ ...prev, [step.id]: !prev[step.id] }))}
                    >
                      <td className="mode-options-control">
                        <input
                          type="checkbox"
                          id={`pipelineStep-${step.id}`}
                          checked={!!pipelineSteps[step.id]}
                          onChange={() => setPipelineSteps((prev) => ({ ...prev, [step.id]: !prev[step.id] }))}
                          onClick={(e) => e.stopPropagation()}
                        />
                      </td>
                      <td className="mode-options-label">
                        <label htmlFor={`pipelineStep-${step.id}`}>{step.label}</label>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            {showOcrDigitalBornOption && (
              <div className="form-row mode-options-row">
                <span className="label-span">OCR options</span>
                <table className="mode-options-table">
                  <tbody>
                    <tr className="mode-options-tr" onClick={() => setOcrDigitalBorn((v) => !v)}>
                      <td className="mode-options-control">
                        <input
                          type="checkbox"
                          id="ocrDigitalBorn"
                          checked={ocrDigitalBorn}
                          onChange={(e) => setOcrDigitalBorn(e.target.checked)}
                          onClick={(e) => e.stopPropagation()}
                        />
                      </td>
                      <td className="mode-options-label">
                        <label htmlFor="ocrDigitalBorn">OCR digital-born PDFs (default: skip searchable-PDF step for digital-born files)</label>
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            )}
            <div className="form-row mode-options-row">
              <span className="label-span">Mode</span>
              <table className="mode-options-table">
                <tbody>
                  <tr className="mode-options-tr" onClick={() => { setPipelineMode('upload'); setProject(''); }}>
                    <td className="mode-options-control">
                      <input
                        type="radio"
                        id="pipelineMode-upload"
                        name="pipelineMode"
                        checked={pipelineMode === 'upload'}
                        onChange={() => { setPipelineMode('upload'); setProject(''); }}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="pipelineMode-upload">Upload (default) — one or more PDFs or images</label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => { setPipelineMode('project'); setFiles([]); }}>
                    <td className="mode-options-control">
                      <input
                        type="radio"
                        id="pipelineMode-project"
                        name="pipelineMode"
                        checked={pipelineMode === 'project'}
                        onChange={() => { setPipelineMode('project'); setFiles([]); }}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="pipelineMode-project">Project (all supported files in project folder)</label>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            {pipelineMode === 'upload' && (
              <div className="form-row">
                <label>
                  <span>File(s) — may choose multiple</span>
                  <input type="file" accept=".pdf,.png,.tif,.tiff,.jpg,.jpeg,.bmp" multiple onChange={(e) => setFiles(Array.from(e.target.files || []))} />
                  {files.length > 0 && <div style={{ marginTop: '0.5rem', fontSize: '0.875rem', color: 'var(--muted)' }}>{files.length} file(s) selected</div>}
                </label>
              </div>
            )}
            {pipelineMode === 'project' && (
              <div className="form-row">
                <label>
                  <span>Project name</span>
                  <input type="text" value={project} onChange={(e) => setProject(e.target.value)} placeholder="project folder name" />
                </label>
              </div>
            )}
            <div className="form-row mode-options-row">
              <span className="label-span">Options</span>
              <table className="mode-options-table">
                <tbody>
                  <tr className="mode-options-tr" onClick={() => setForceRefresh((v) => !v)}>
                    <td className="mode-options-control">
                      <input
                        type="checkbox"
                        id="pipelineForceRefresh"
                        checked={forceRefresh}
                        onChange={(e) => setForceRefresh(e.target.checked)}
                        onClick={(e) => e.stopPropagation()}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="pipelineForceRefresh">Force refresh — delete cached layout JSON and regenerate outputs (keeps formulas if prior layout had them)</label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => setEnableFormulas((v) => !v)}>
                    <td className="mode-options-control">
                      <input
                        type="checkbox"
                        id="pipelineEnableFormulas"
                        checked={enableFormulas}
                        onChange={(e) => setEnableFormulas(e.target.checked)}
                        onClick={(e) => e.stopPropagation()}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="pipelineEnableFormulas">Enable formulas — Azure layout formula feature (off by default; regenerates layout if cache was built without formulas)</label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => anyAltTextConfigured && setEnableAltText((v) => !v)}>
                    <td className="mode-options-control">
                      <input
                        type="checkbox"
                        id="pipelineEnableAltText"
                        checked={enableAltText}
                        disabled={!anyAltTextConfigured}
                        onChange={(e) => setEnableAltText(e.target.checked)}
                        onClick={(e) => e.stopPropagation()}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="pipelineEnableAltText">
                        Generate figure alt text — vision LLM (OpenAI / Gemini / Claude; off by default)
                        {!anyAltTextConfigured && ' — configure an API key in application.properties'}
                      </label>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            {enableAltText && anyAltTextConfigured && (
              <div className="form-row" style={{ display: 'flex', gap: '1rem', flexWrap: 'wrap' }}>
                <label>
                  <span>Alt-text provider</span>
                  <select
                    value={altTextProvider || altTextConfig?.defaultProvider || ''}
                    onChange={(e) => setAltTextProvider(e.target.value)}
                  >
                    {altTextProviders.map((p) => (
                      <option key={p.id} value={p.id} disabled={!p.configured}>
                        {p.label}{p.configured ? '' : ' (not configured)'}
                      </option>
                    ))}
                  </select>
                </label>
                <label>
                  <span>Model</span>
                  <select value={altTextModel || ''} onChange={(e) => setAltTextModel(e.target.value)}>
                    {altModelOptions.map((m) => (
                      <option key={m} value={m}>{m}</option>
                    ))}
                  </select>
                </label>
              </div>
            )}
            <div className="service-info" style={{ marginBottom: '1rem', padding: '0.75rem 1rem', background: 'rgba(0, 32, 91, 0.06)', border: '1px solid #ADC7DC', borderRadius: '6px', fontSize: '0.875rem', color: 'var(--text, #333)' }}>
              <strong>How it works:</strong> Runs the selected steps in order: digital-born report → AURA searchable PDF → accessible tagging → accessibility report. Tagging uses the OCRed PDF when available; reports use tagged PDFs when tagging ran.
            </div>
          </>
        )}
        {serviceId === 'enhanceLayoutJsonWithMathpixIfPossible' && (
          <>
            <div className="form-row mode-options-row">
              <span className="label-span">Mode</span>
              <table className="mode-options-table">
                <tbody>
                  <tr className="mode-options-tr" onClick={() => { setEnhanceMode('upload'); setProject(''); }}>
                    <td className="mode-options-control">
                      <input
                        type="radio"
                        id="enhanceMode-upload"
                        name="enhanceMode"
                        checked={enhanceMode === 'upload'}
                        onChange={() => { setEnhanceMode('upload'); setProject(''); }}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="enhanceMode-upload">Upload (default) — one or more PDFs</label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => { setEnhanceMode('project'); setFiles([]); }}>
                    <td className="mode-options-control">
                      <input
                        type="radio"
                        id="enhanceMode-project"
                        name="enhanceMode"
                        checked={enhanceMode === 'project'}
                        onChange={() => { setEnhanceMode('project'); setFiles([]); }}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="enhanceMode-project">Project (enhance all PDFs in a project folder)</label>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            {enhanceMode === 'upload' && (
              <div className="form-row">
                <label>
                  <span>File(s) — may choose multiple</span>
                  <input type="file" accept=".pdf" multiple onChange={(e) => setFiles(Array.from(e.target.files || []))} />
                  {files.length > 0 && <div style={{ marginTop: '0.5rem', fontSize: '0.875rem', color: 'var(--muted)' }}>{files.length} file(s) selected</div>}
                </label>
              </div>
            )}
            {enhanceMode === 'project' && (
              <div className="form-row">
                <label>
                  <span>Project name</span>
                  <input type="text" value={project} onChange={(e) => setProject(e.target.value)} placeholder="project folder name" />
                </label>
              </div>
            )}
            <div className="form-row mode-options-row">
              <span className="label-span">Options</span>
              <table className="mode-options-table">
                <tbody>
                  <tr className="mode-options-tr" onClick={() => setForceRefresh((v) => !v)}>
                    <td className="mode-options-control">
                      <input
                        type="checkbox"
                        id="enhanceForceRefresh"
                        checked={forceRefresh}
                        onChange={(e) => setForceRefresh(e.target.checked)}
                        onClick={(e) => e.stopPropagation()}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="enhanceForceRefresh">Force refresh — delete cached layout JSON and regenerate from Azure</label>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <div className="service-info" style={{ marginBottom: '1rem', padding: '0.75rem 1rem', background: 'rgba(0, 32, 91, 0.06)', border: '1px solid #ADC7DC', borderRadius: '6px', fontSize: '0.875rem', color: 'var(--text, #333)' }}>
              <strong>Output:</strong> Writes a new enhanced JSON next to your Azure layout JSON in <code>layoutJson/</code> with suffix <code>.mathpix-layout.json</code>. The original Azure JSON (<code>&lt;file&gt;.json</code>) is not overwritten.
            </div>
          </>
        )}
        {serviceId === 'getLayoutJson' && (
          <>
            <div className="form-row mode-options-row">
              <span className="label-span">Mode</span>
              <table className="mode-options-table">
                <tbody>
                  <tr className="mode-options-tr" onClick={() => { setLayoutJsonMode('upload'); setProject(''); }}>
                    <td className="mode-options-control">
                      <input
                        type="radio"
                        id="layoutJsonMode-upload"
                        name="layoutJsonMode"
                        checked={layoutJsonMode === 'upload'}
                        onChange={() => { setLayoutJsonMode('upload'); setProject(''); }}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="layoutJsonMode-upload">Upload (default) — one or more PDFs or images</label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => { setLayoutJsonMode('project'); setFiles([]); }}>
                    <td className="mode-options-control">
                      <input
                        type="radio"
                        id="layoutJsonMode-project"
                        name="layoutJsonMode"
                        checked={layoutJsonMode === 'project'}
                        onChange={() => { setLayoutJsonMode('project'); setFiles([]); }}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="layoutJsonMode-project">Project (all supported files in project folder)</label>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            {layoutJsonMode === 'upload' && (
              <div className="form-row">
                <label>
                  <span>File(s) — may choose multiple</span>
                  <input type="file" accept=".pdf,.png,.tif,.tiff,.jpg,.jpeg,.bmp" multiple onChange={(e) => setFiles(Array.from(e.target.files || []))} />
                  {files.length > 0 && <div style={{ marginTop: '0.5rem', fontSize: '0.875rem', color: 'var(--muted)' }}>{files.length} file(s) selected</div>}
                </label>
              </div>
            )}
            {layoutJsonMode === 'project' && (
              <div className="form-row">
                <label>
                  <span>Project name</span>
                  <input type="text" value={project} onChange={(e) => setProject(e.target.value)} placeholder="project folder name" />
                </label>
              </div>
            )}
            <div className="form-row mode-options-row">
              <span className="label-span">Options</span>
              <table className="mode-options-table">
                <tbody>
                  <tr className="mode-options-tr" onClick={() => setEnableFormulas((v) => !v)}>
                    <td className="mode-options-control">
                      <input
                        type="checkbox"
                        id="layoutJsonEnableFormulas"
                        checked={enableFormulas}
                        onChange={(e) => setEnableFormulas(e.target.checked)}
                        onClick={(e) => e.stopPropagation()}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="layoutJsonEnableFormulas">Enable formulas — Azure layout formula feature (off by default; use Force refresh when changing)</label>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <div className="service-info" style={{ marginBottom: '1rem', padding: '0.75rem 1rem', background: 'rgba(0, 32, 91, 0.06)', border: '1px solid #ADC7DC', borderRadius: '6px', fontSize: '0.875rem', color: 'var(--text, #333)' }}>
              <strong>Output:</strong> Azure layout JSON for each file, saved under <code>layoutJson/</code> (upload mode: your user folder; project mode: <code>projects/&lt;name&gt;/layoutJson/</code>).
            </div>
          </>
        )}
        {serviceId === 'detectDigitalBorn' && (
          <>
            <div className="form-row mode-options-row">
              <span className="label-span">Mode</span>
              <table className="mode-options-table">
                <tbody>
                  <tr className="mode-options-tr" onClick={() => { setDetectDigitalBornMode('upload'); setProject(''); }}>
                    <td className="mode-options-control">
                      <input
                        type="radio"
                        id="detectDigitalBornMode-upload"
                        name="detectDigitalBornMode"
                        checked={detectDigitalBornMode === 'upload'}
                        onChange={() => { setDetectDigitalBornMode('upload'); setProject(''); }}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="detectDigitalBornMode-upload">Upload (default) — one or more PDFs</label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => { setDetectDigitalBornMode('project'); setFiles([]); }}>
                    <td className="mode-options-control">
                      <input
                        type="radio"
                        id="detectDigitalBornMode-project"
                        name="detectDigitalBornMode"
                        checked={detectDigitalBornMode === 'project'}
                        onChange={() => { setDetectDigitalBornMode('project'); setFiles([]); }}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="detectDigitalBornMode-project">Project (all PDFs in a project folder)</label>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            {detectDigitalBornMode === 'upload' && (
              <div className="form-row">
                <label>
                  <span>File(s) — may choose multiple</span>
                  <input type="file" accept=".pdf" multiple onChange={(e) => setFiles(Array.from(e.target.files || []))} />
                  {files.length > 0 && <div style={{ marginTop: '0.5rem', fontSize: '0.875rem', color: 'var(--muted)' }}>{files.length} file(s) selected</div>}
                </label>
              </div>
            )}
            {detectDigitalBornMode === 'project' && (
              <div className="form-row">
                <label>
                  <span>Project name</span>
                  <input type="text" value={project} onChange={(e) => setProject(e.target.value)} placeholder="project folder name" />
                </label>
              </div>
            )}
            <div className="service-info" style={{ marginBottom: '1rem', padding: '0.75rem 1rem', background: 'rgba(0, 32, 91, 0.06)', border: '1px solid #ADC7DC', borderRadius: '6px', fontSize: '0.875rem', color: 'var(--text, #333)' }}>
              <strong>Output:</strong> Writes <code>digital_born_report.csv</code> with columns <code>filename</code>, <code>digital_born</code>, <code>extracted_text_len</code>, and <code>invisible_text_show_ratio</code>. Upload mode saves the report in your user folder; project mode saves it under <code>projects/&lt;name&gt;/</code>. Download it from the <strong>Downloads</strong> tab after the job completes.
            </div>
          </>
        )}
        {serviceId === 'getSearchablePDF' && (
          <>
            <div className="form-row mode-options-row">
              <span className="label-span">Mode</span>
              <table className="mode-options-table">
                <tbody>
                  <tr className="mode-options-tr" onClick={() => { setAuraSearchablePdfMode('upload'); setProject(''); }}>
                    <td className="mode-options-control">
                      <input
                        type="radio"
                        id="auraSearchablePdfMode-upload"
                        name="auraSearchablePdfMode"
                        checked={auraSearchablePdfMode === 'upload'}
                        onChange={() => { setAuraSearchablePdfMode('upload'); setProject(''); }}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="auraSearchablePdfMode-upload">Upload (default) — one or more PDFs or images</label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => { setAuraSearchablePdfMode('project'); setFiles([]); }}>
                    <td className="mode-options-control">
                      <input
                        type="radio"
                        id="auraSearchablePdfMode-project"
                        name="auraSearchablePdfMode"
                        checked={auraSearchablePdfMode === 'project'}
                        onChange={() => { setAuraSearchablePdfMode('project'); setFiles([]); }}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="auraSearchablePdfMode-project">Project (all supported files in project folder)</label>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            {auraSearchablePdfMode === 'upload' && (
              <div className="form-row">
                <label>
                  <span>File(s) — may choose multiple</span>
                  <input type="file" accept=".pdf,.png,.tif,.tiff,.jpg,.jpeg,.bmp" multiple onChange={(e) => setFiles(Array.from(e.target.files || []))} />
                  {files.length > 0 && <div style={{ marginTop: '0.5rem', fontSize: '0.875rem', color: 'var(--muted)' }}>{files.length} file(s) selected</div>}
                </label>
              </div>
            )}
            {auraSearchablePdfMode === 'project' && (
              <div className="form-row">
                <label>
                  <span>Project name</span>
                  <input type="text" value={project} onChange={(e) => setProject(e.target.value)} placeholder="project folder name" />
                </label>
              </div>
            )}
            <div className="form-row mode-options-row">
              <span className="label-span">Options</span>
              <table className="mode-options-table">
                <tbody>
                  <tr className="mode-options-tr" onClick={() => setForceRefresh((v) => !v)}>
                    <td className="mode-options-control">
                      <input
                        type="checkbox"
                        id="auraSearchablePdfForceRefresh"
                        checked={forceRefresh}
                        onChange={(e) => setForceRefresh(e.target.checked)}
                        onClick={(e) => e.stopPropagation()}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="auraSearchablePdfForceRefresh">Force refresh — delete cached layout JSON and regenerate from Azure</label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => setEnableFormulas((v) => !v)}>
                    <td className="mode-options-control">
                      <input
                        type="checkbox"
                        id="auraSearchablePdfEnableFormulas"
                        checked={enableFormulas}
                        onChange={(e) => setEnableFormulas(e.target.checked)}
                        onClick={(e) => e.stopPropagation()}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="auraSearchablePdfEnableFormulas">Enable formulas — Azure layout formula feature (off by default; regenerates layout if cache was built without formulas)</label>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <div className="service-info" style={{ marginBottom: '1rem', padding: '0.75rem 1rem', background: 'rgba(0, 32, 91, 0.06)', border: '1px solid #ADC7DC', borderRadius: '6px', fontSize: '0.875rem', color: 'var(--text, #333)' }}>
              <strong>How it works:</strong> Uses Azure layout JSON (run Get Layout JSON first if needed). Strips existing OCR from PDFs, then overlays invisible text from the JSON using PDFBox. Output to <code>searchablePDF/</code> as <code>OCRed-&lt;name&gt;.pdf</code>.
            </div>
          </>
        )}
        {serviceId === 'taggingPdf' && (
          <>
            <div className="form-row mode-options-row">
              <span className="label-span">Mode</span>
              <table className="mode-options-table">
                <tbody>
                  <tr className="mode-options-tr" onClick={() => { setTaggingMode('upload'); setProject(''); }}>
                    <td className="mode-options-control">
                      <input
                        type="radio"
                        id="taggingMode-upload"
                        name="taggingMode"
                        checked={taggingMode === 'upload'}
                        onChange={() => { setTaggingMode('upload'); setProject(''); }}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="taggingMode-upload">Upload (default) — one or more PDFs or images</label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => { setTaggingMode('project'); setFiles([]); }}>
                    <td className="mode-options-control">
                      <input
                        type="radio"
                        id="taggingMode-project"
                        name="taggingMode"
                        checked={taggingMode === 'project'}
                        onChange={() => { setTaggingMode('project'); setFiles([]); }}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="taggingMode-project">Project (all supported files in project folder)</label>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            {taggingMode === 'upload' && (
              <div className="form-row">
                <label>
                  <span>File(s) — may choose multiple</span>
                  <input type="file" accept=".pdf,.png,.tif,.tiff,.jpg,.jpeg,.bmp" multiple onChange={(e) => setFiles(Array.from(e.target.files || []))} />
                  {files.length > 0 && <div style={{ marginTop: '0.5rem', fontSize: '0.875rem', color: 'var(--muted)' }}>{files.length} file(s) selected</div>}
                </label>
              </div>
            )}
            {taggingMode === 'project' && (
              <div className="form-row">
                <label>
                  <span>Project name</span>
                  <input type="text" value={project} onChange={(e) => setProject(e.target.value)} placeholder="project folder name" />
                </label>
              </div>
            )}
            <div className="form-row mode-options-row">
              <span className="label-span">Options</span>
              <table className="mode-options-table">
                <tbody>
                  <tr className="mode-options-tr" onClick={() => setForceRefresh((v) => !v)}>
                    <td className="mode-options-control">
                      <input
                        type="checkbox"
                        id="taggingForceRefresh"
                        checked={forceRefresh}
                        onChange={(e) => setForceRefresh(e.target.checked)}
                        onClick={(e) => e.stopPropagation()}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="taggingForceRefresh">Force refresh — delete cached layout JSON and regenerate from Azure (keeps formulas if prior layout had them)</label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => setEnableFormulas((v) => !v)}>
                    <td className="mode-options-control">
                      <input
                        type="checkbox"
                        id="taggingEnableFormulas"
                        checked={enableFormulas}
                        onChange={(e) => setEnableFormulas(e.target.checked)}
                        onClick={(e) => e.stopPropagation()}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="taggingEnableFormulas">Enable formulas — Azure layout formula feature (off by default; regenerates layout if cache was built without formulas)</label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => anyAltTextConfigured && setEnableAltText((v) => !v)}>
                    <td className="mode-options-control">
                      <input
                        type="checkbox"
                        id="taggingEnableAltText"
                        checked={enableAltText}
                        disabled={!anyAltTextConfigured}
                        onChange={(e) => setEnableAltText(e.target.checked)}
                        onClick={(e) => e.stopPropagation()}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="taggingEnableAltText">
                        Generate figure alt text — vision LLM (OpenAI / Gemini / Claude; off by default)
                        {!anyAltTextConfigured && ' — configure an API key in application.properties'}
                      </label>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            {enableAltText && anyAltTextConfigured && (
              <div className="form-row" style={{ display: 'flex', gap: '1rem', flexWrap: 'wrap' }}>
                <label>
                  <span>Alt-text provider</span>
                  <select
                    value={altTextProvider || altTextConfig?.defaultProvider || ''}
                    onChange={(e) => setAltTextProvider(e.target.value)}
                  >
                    {altTextProviders.map((p) => (
                      <option key={p.id} value={p.id} disabled={!p.configured}>
                        {p.label}{p.configured ? '' : ' (not configured)'}
                      </option>
                    ))}
                  </select>
                </label>
                <label>
                  <span>Model</span>
                  <select value={altTextModel || ''} onChange={(e) => setAltTextModel(e.target.value)}>
                    {altModelOptions.map((m) => (
                      <option key={m} value={m}>{m}</option>
                    ))}
                  </select>
                </label>
              </div>
            )}
            <div className="service-info" style={{ marginBottom: '1rem', padding: '0.75rem 1rem', background: 'rgba(0, 32, 91, 0.06)', border: '1px solid #ADC7DC', borderRadius: '6px', fontSize: '0.875rem', color: 'var(--text, #333)' }}>
              <strong>Output:</strong> Tags the uploaded PDF (digital-born, OCRed, or scanned) directly into <code>Tagged-&lt;name&gt;.pdf</code> in <code>searchablePDF/</code>. No re-OCR step is performed — the visual layer comes from the source PDF and tag structure comes from a cached layout JSON. If no layout JSON is found, one is generated from Azure on the fly.
            </div>
          </>
        )}

        {serviceId === 'exportPageText' && (
          <>
            <div className="form-row mode-options-row">
              <span className="label-span">Mode</span>
              <table className="mode-options-table">
                <tbody>
                  <tr className="mode-options-tr" onClick={() => { setPageTextMode('upload'); setProject(''); }}>
                    <td className="mode-options-control">
                      <input
                        type="radio"
                        id="pageTextMode-upload"
                        name="pageTextMode"
                        checked={pageTextMode === 'upload'}
                        onChange={() => { setPageTextMode('upload'); setProject(''); }}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="pageTextMode-upload">Upload (default) — one or more PDFs or images</label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => { setPageTextMode('project'); setFiles([]); }}>
                    <td className="mode-options-control">
                      <input
                        type="radio"
                        id="pageTextMode-project"
                        name="pageTextMode"
                        checked={pageTextMode === 'project'}
                        onChange={() => { setPageTextMode('project'); setFiles([]); }}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="pageTextMode-project">Project (all supported files in project folder)</label>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            {pageTextMode === 'upload' && (
              <div className="form-row">
                <label>
                  <span>File(s) — may choose multiple</span>
                  <input type="file" accept=".pdf,.png,.tif,.tiff,.jpg,.jpeg,.bmp" multiple onChange={(e) => setFiles(Array.from(e.target.files || []))} />
                  {files.length > 0 && <div style={{ marginTop: '0.5rem', fontSize: '0.875rem', color: 'var(--muted)' }}>{files.length} file(s) selected</div>}
                </label>
              </div>
            )}
            {pageTextMode === 'project' && (
              <div className="form-row">
                <label>
                  <span>Project name</span>
                  <input type="text" value={project} onChange={(e) => setProject(e.target.value)} placeholder="project folder name" />
                </label>
              </div>
            )}
            <div className="form-row mode-options-row">
              <span className="label-span">Options</span>
              <table className="mode-options-table">
                <tbody>
                  <tr className="mode-options-tr" onClick={() => setForceRefresh((v) => !v)}>
                    <td className="mode-options-control">
                      <input type="checkbox" id="pageTextForceRefresh" checked={forceRefresh} onChange={(e) => setForceRefresh(e.target.checked)} onClick={(e) => e.stopPropagation()} />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="pageTextForceRefresh">Force refresh — delete cached layout JSON and regenerate from Azure</label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => setEnableFormulas((v) => !v)}>
                    <td className="mode-options-control">
                      <input type="checkbox" id="pageTextEnableFormulas" checked={enableFormulas} onChange={(e) => setEnableFormulas(e.target.checked)} onClick={(e) => e.stopPropagation()} />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="pageTextEnableFormulas">Enable formulas — Azure layout formula feature</label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => anyAltTextConfigured && setEnableAltText((v) => !v)}>
                    <td className="mode-options-control">
                      <input type="checkbox" id="pageTextEnableAltText" checked={enableAltText} disabled={!anyAltTextConfigured} onChange={(e) => setEnableAltText(e.target.checked)} onClick={(e) => e.stopPropagation()} />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="pageTextEnableAltText">
                        Generate figure alt text — vision LLM (for [alternate text: …] markers)
                        {!anyAltTextConfigured && ' — configure an API key in application.properties'}
                      </label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => setEnableAccessiblePdf((v) => !v)}>
                    <td className="mode-options-control">
                      <input type="checkbox" id="pageTextEnableAccessiblePdf" checked={enableAccessiblePdf} onChange={(e) => setEnableAccessiblePdf(e.target.checked)} onClick={(e) => e.stopPropagation()} />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="pageTextEnableAccessiblePdf">
                        Also generate accessible PDF (PDF/UA-2) — writes <code>Tagged-&lt;name&gt;.pdf</code> from the same layout JSON (no extra Azure call)
                      </label>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            {enableAltText && anyAltTextConfigured && (
              <div className="form-row" style={{ display: 'flex', gap: '1rem', flexWrap: 'wrap' }}>
                <label>
                  <span>Alt-text provider</span>
                  <select value={altTextProvider || altTextConfig?.defaultProvider || ''} onChange={(e) => setAltTextProvider(e.target.value)}>
                    {altTextProviders.map((p) => (
                      <option key={p.id} value={p.id} disabled={!p.configured}>{p.label}{p.configured ? '' : ' (not configured)'}</option>
                    ))}
                  </select>
                </label>
                <label>
                  <span>Model</span>
                  <select value={altTextModel || ''} onChange={(e) => setAltTextModel(e.target.value)}>
                    {altModelOptions.map((m) => (<option key={m} value={m}>{m}</option>))}
                  </select>
                </label>
              </div>
            )}
            <div className="form-row mode-options-row">
              <span className="label-span">Output format</span>
              <table className="mode-options-table">
                <tbody>
                  <tr className="mode-options-tr" onClick={() => setPageTextFigureMode('textOnly')}>
                    <td className="mode-options-control">
                      <input type="radio" id="pageText-textOnly" name="pageTextFigureMode" checked={pageTextFigureMode === 'textOnly'} onChange={() => setPageTextFigureMode('textOnly')} />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="pageText-textOnly">Text only — paragraphs and formulas; omit figures</label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => setPageTextFigureMode('withAltText')}>
                    <td className="mode-options-control">
                      <input type="radio" id="pageText-withAltText" name="pageTextFigureMode" checked={pageTextFigureMode === 'withAltText'} onChange={() => setPageTextFigureMode('withAltText')} />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="pageText-withAltText">Text with alternate text — figures as [alternate text: …] in reading order</label>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <div className="service-info" style={{ marginBottom: '1rem', padding: '0.75rem 1rem', background: 'rgba(0, 32, 91, 0.06)', border: '1px solid #ADC7DC', borderRadius: '6px', fontSize: '0.875rem', color: 'var(--text, #333)' }}>
              <strong>Output:</strong> One layout JSON resolution per file, then page text (<code>&lt;name&gt;-page-text.zip</code> under <code>pageText/</code>) and optionally an accessible PDF (<code>Tagged-&lt;name&gt;.pdf</code> under <code>searchablePDF/</code>). Tagging reuses the same JSON — no second Azure layout call.
            </div>
          </>
        )}

        {serviceId === 'generateAccessibilityReport' && (
          <>
            <div className="form-row mode-options-row">
              <span className="label-span">Mode</span>
              <table className="mode-options-table">
                <tbody>
                  <tr className="mode-options-tr" onClick={() => { setAccessibilityReportMode('upload'); setProject(''); }}>
                    <td className="mode-options-control">
                      <input
                        type="radio"
                        id="accessibilityReportMode-upload"
                        name="accessibilityReportMode"
                        checked={accessibilityReportMode === 'upload'}
                        onChange={() => { setAccessibilityReportMode('upload'); setProject(''); }}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="accessibilityReportMode-upload">Upload (default) — one or more PDFs</label>
                    </td>
                  </tr>
                  <tr className="mode-options-tr" onClick={() => { setAccessibilityReportMode('project'); setFiles([]); }}>
                    <td className="mode-options-control">
                      <input
                        type="radio"
                        id="accessibilityReportMode-project"
                        name="accessibilityReportMode"
                        checked={accessibilityReportMode === 'project'}
                        onChange={() => { setAccessibilityReportMode('project'); setFiles([]); }}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="accessibilityReportMode-project">Project (all PDFs in a project folder)</label>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            {accessibilityReportMode === 'upload' && (
              <div className="form-row">
                <label>
                  <span>File(s) — may choose multiple</span>
                  <input type="file" accept=".pdf" multiple onChange={(e) => setFiles(Array.from(e.target.files || []))} />
                  {files.length > 0 && <div style={{ marginTop: '0.5rem', fontSize: '0.875rem', color: 'var(--muted)' }}>{files.length} file(s) selected</div>}
                </label>
              </div>
            )}
            {accessibilityReportMode === 'project' && (
              <div className="form-row">
                <label>
                  <span>Project name</span>
                  <input type="text" value={project} onChange={(e) => setProject(e.target.value)} placeholder="project folder name" />
                </label>
              </div>
            )}
            <div className="form-row mode-options-row">
              <span className="label-span">Options</span>
              <table className="mode-options-table">
                <tbody>
                  <tr className="mode-options-tr" onClick={() => setForceRefresh((v) => !v)}>
                    <td className="mode-options-control">
                      <input
                        type="checkbox"
                        id="accessibilityReportForceRefresh"
                        checked={forceRefresh}
                        onChange={(e) => setForceRefresh(e.target.checked)}
                        onClick={(e) => e.stopPropagation()}
                      />
                    </td>
                    <td className="mode-options-label">
                      <label htmlFor="accessibilityReportForceRefresh">Force refresh — regenerate report even if one already exists</label>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <div className="service-info" style={{ marginBottom: '1rem', padding: '0.75rem 1rem', background: 'rgba(0, 32, 91, 0.06)', border: '1px solid #ADC7DC', borderRadius: '6px', fontSize: '0.875rem', color: 'var(--text, #333)' }}>
              <strong>Output:</strong> Runs veraPDF PDF/UA-2 validation on each PDF and writes an HTML report to <code>accessibilityReports/</code> as <code>&lt;name&gt;-accessibility-report.html</code>.
            </div>
          </>
        )}

        {serviceId !== 'enhanceLayoutJsonWithMathpixIfPossible' && serviceId !== 'getLayoutJson' && serviceId !== 'detectDigitalBorn' && serviceId !== 'taggingPdf' && serviceId !== 'exportPageText' && serviceId !== 'getSearchablePDF' && serviceId !== 'generateAccessibilityReport' && serviceId !== 'runPipeline' && needProject && (
          <div className="form-row"><label><span>Project name</span><input type="text" value={project} onChange={(e) => setProject(e.target.value)} placeholder="project folder name" /></label></div>
        )}
        {serviceId !== 'enhanceLayoutJsonWithMathpixIfPossible' && serviceId !== 'getLayoutJson' && serviceId !== 'detectDigitalBorn' && serviceId !== 'taggingPdf' && serviceId !== 'exportPageText' && serviceId !== 'getSearchablePDF' && serviceId !== 'generateAccessibilityReport' && serviceId !== 'runPipeline' && needFile && needMultipleFiles && (
          <div className="form-row"><label><span>File(s) - may choose multiple</span><input type="file" accept=".pdf,.png,.tif,.tiff,.jpg,.jpeg,.bmp" multiple onChange={(e) => setFiles(Array.from(e.target.files || []))} />{files.length > 0 && <div style={{ marginTop: '0.5rem', fontSize: '0.875rem', color: 'var(--muted)' }}>{files.length} file(s) selected</div>}</label></div>
        )}
        {serviceId !== 'enhanceLayoutJsonWithMathpixIfPossible' && serviceId !== 'getLayoutJson' && serviceId !== 'detectDigitalBorn' && serviceId !== 'taggingPdf' && serviceId !== 'exportPageText' && serviceId !== 'getSearchablePDF' && serviceId !== 'generateAccessibilityReport' && serviceId !== 'runPipeline' && needFile && !needMultipleFiles && (
          <div className="form-row"><label><span>File</span><input type="file" accept=".pdf,.png,.tif,.tiff,.jpg,.jpeg,.bmp" onChange={(e) => setFile(e.target.files?.[0] ?? null)} /></label></div>
        )}
        {serviceId === 'mathpixJsonService' && (<><div className="form-row"><label><span>Mathpix pages (optional)</span><input type="text" value={mathpixPages} onChange={(e) => setMathpixPages(e.target.value)} placeholder='Examples: "1", "3-5", "1,3-5" (leave blank for all pages)' /></label></div><div className="service-info" style={{ marginBottom: '1rem', padding: '0.75rem 1rem', background: 'rgba(0, 32, 91, 0.06)', border: '1px solid #ADC7DC', borderRadius: '6px', fontSize: '0.875rem', color: 'var(--text, #333)' }}><strong>Mathpix JSON:</strong> Upload a PDF and optionally specify page numbers or ranges (e.g. <code>1</code>, <code>3-5</code>, <code>1,3-5</code>). If left blank, all pages of the PDF are sent to Mathpix. Output: <code>*_all.mathpix.json</code> (or page-ranged) in <code>layoutJson/</code>, and the matching Word file in <code>mathpixDocs/</code>.</div></>)}
        <button type="submit" disabled={!canRun}>{loading ? 'Running…' : 'Run'}</button>
      </form>
      {result !== '' && <div className="result" style={{ marginTop: '1rem', padding: '0.75rem', background: 'rgba(0, 32, 91, 0.06)', border: '1px solid #ADC7DC', borderRadius: '6px', fontSize: '0.875rem', whiteSpace: 'pre-wrap', wordBreak: 'break-word' }}>{result}</div>}
    </div>
  );
}
