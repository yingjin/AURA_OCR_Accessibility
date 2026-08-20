import { useState, useEffect, lazy, Suspense } from 'react';
import './App.css';
import { LoginForm, IcrForm, DownloadsTab, JobsTab, AddUserForm, ManageUsers } from './components/AppTabsAndForms';

const LayoutVisualizationTab = lazy(() =>
  import('./components/LayoutVisualization').then((mod) => ({ default: mod.LayoutVisualizationTab }))
);
import { getPendingJobs, removePendingJob } from './utils/pendingJobs';

function countDownloadables(data) {
  if (!data || typeof data !== 'object' || !data.byService) return 0;
  let count = 0;
  const byService = data.byService;
  Object.values(byService).forEach((serviceData) => {
    if (!serviceData) return;
    if (Array.isArray(serviceData.files)) {
      count += serviceData.files.length;
    } else if (typeof serviceData === 'object') {
      Object.values(serviceData).forEach((projectData) => {
        if (projectData && Array.isArray(projectData.files)) {
          count += projectData.files.length;
        }
      });
    }
  });
  return count;
}

export default function App() {
  const [user, setUser] = useState(null);
  const [loading, setLoading] = useState(true);
  const [loginError, setLoginError] = useState(null);
  const [adminMessage, setAdminMessage] = useState(null);
  const [downloadsRefresh, setDownloadsRefresh] = useState(0);
  const [downloadsCount, setDownloadsCount] = useState(0);
  const [pendingJobCount, setPendingJobCount] = useState(0);
  const [activeTab, setActiveTab] = useState('services');
  const [displayServiceIds, setDisplayServiceIds] = useState(null);
  const [altTextConfig, setAltTextConfig] = useState(null);

  useEffect(() => {
    let cancelled = false;
    fetch('/api/me', { credentials: 'include' })
      .then((res) => (res.ok ? res.json() : null))
      .then((data) => {
        if (!cancelled && data) setUser({ username: data.username, userId: data.userId, roles: data.roles || [], services: data.services || [] });
      })
      .catch(() => {})
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => { cancelled = true; };
  }, []);

  useEffect(() => {
    if (!user) {
      setDisplayServiceIds(null);
      setAltTextConfig(null);
      return undefined;
    }
    let cancelled = false;
    fetch('/api/config/services', { credentials: 'include' })
      .then((res) => (res.ok ? res.json() : null))
      .then((data) => {
        if (!cancelled && data && Array.isArray(data.displayServices)) {
          setDisplayServiceIds(data.displayServices);
        }
      })
      .catch(() => {});
    fetch('/api/config/alt-text', { credentials: 'include' })
      .then((res) => (res.ok ? res.json() : null))
      .then((data) => {
        if (!cancelled && data) setAltTextConfig(data);
      })
      .catch(() => {});
    return () => { cancelled = true; };
  }, [user]);

  // Fetch downloads count when logged in
  useEffect(() => {
    if (!user) {
      setDownloadsCount(0);
      return;
    }
    let cancelled = false;
    const poll = () => {
      fetch('/api/downloads', { credentials: 'include' })
        .then((res) => (res.ok ? res.json() : null))
        .then((data) => {
          if (!cancelled && data) setDownloadsCount(countDownloadables(data));
        })
        .catch(() => {});
    };
    poll();
    const id = setInterval(poll, 5000);
    return () => {
      cancelled = true;
      clearInterval(id);
    };
  }, [user, downloadsRefresh]);

  // Track background jobs across logout/login via localStorage + /api/jobs/{id}
  useEffect(() => {
    if (!user) {
      setPendingJobCount(0);
      return undefined;
    }
    let cancelled = false;
    const pollPendingJobs = async () => {
      const pending = getPendingJobs();
      if (!cancelled) setPendingJobCount(pending.length);
      if (pending.length === 0) return;
      let refreshedDownloads = false;
      for (const entry of pending) {
        try {
          const res = await fetch(`/api/jobs/${entry.jobId}`, { credentials: 'include' });
          if (res.status === 404) {
            removePendingJob(entry.jobId);
            continue;
          }
          if (!res.ok) continue;
          const data = await res.json();
          if (data.status === 'completed' || data.status === 'failed') {
            removePendingJob(entry.jobId);
            refreshedDownloads = true;
          }
        } catch {
          // server may still be processing after logout/re-login
        }
      }
      if (!cancelled) setPendingJobCount(getPendingJobs().length);
      if (refreshedDownloads && !cancelled) setDownloadsRefresh((k) => k + 1);
    };
    pollPendingJobs();
    const id = setInterval(pollPendingJobs, 5000);
    return () => {
      cancelled = true;
      clearInterval(id);
    };
  }, [user]);

  async function handleLoginSuccess(loginData) {
    setLoginError(null);
    try {
      const res = await fetch('/api/me', { credentials: 'include' });
      if (res.ok) {
        const data = await res.json();
        setUser({ username: data.username, userId: data.userId, roles: data.roles || [], services: data.services || [] });
      } else {
        setUser({ username: loginData.username, userId: loginData.userId, roles: [], services: [] });
      }
    } catch (_) {
      setUser({ username: loginData.username, userId: loginData.userId, roles: [], services: [] });
    }
  }

  async function handleLogout() {
    try {
      await fetch('/logout', { method: 'POST', credentials: 'include' });
    } catch (_) {}
    setUser(null);
    setActiveTab('services');
  }

  const isAdmin = user && user.roles && Array.isArray(user.roles) && user.roles.includes('admin');

  if (loading) {
    return (
      <div className="app app-with-sidebar">
        <aside className="app-sidebar">
          <h1 className="sidebar-brand">AURA OCR</h1>
          <p className="sidebar-loading">Checking login…</p>
        </aside>
        <main className="app-main" />
      </div>
    );
  }

  try {
    return (
      <div className="app app-with-sidebar">
        <aside className="app-sidebar">
          <h1 className="sidebar-brand">AURA OCR</h1>

          {user ? (
            <>
              <nav className="sidebar-nav">
                <button
                  type="button"
                  className={`sidebar-btn ${activeTab === 'services' ? 'active' : ''}`}
                  onClick={() => setActiveTab('services')}
                >
                  Services
                </button>
                <div className="sidebar-download-wrap">
                  <button
                    type="button"
                    className={`sidebar-btn ${activeTab === 'downloads' ? 'active' : ''}`}
                    onClick={() => setActiveTab('downloads')}
                  >
                    Downloads
                  </button>
                  <span className="sidebar-badge" data-count={downloadsCount} title="Total downloadable files">
                    {downloadsCount} file{downloadsCount !== 1 ? 's' : ''}
                  </span>
                </div>
                <button
                  type="button"
                  className={`sidebar-btn ${activeTab === 'layoutVisualization' ? 'active' : ''}`}
                  onClick={() => setActiveTab('layoutVisualization')}
                >
                  Layout Visualization
                </button>
                <button
                  type="button"
                  className={`sidebar-btn ${activeTab === 'jobs' ? 'active' : ''}`}
                  onClick={() => setActiveTab('jobs')}
                >
                  Jobs
                </button>
                {isAdmin && (
                  <>
                    <button
                      type="button"
                      className={`sidebar-btn ${activeTab === 'addUser' ? 'active' : ''}`}
                      onClick={() => setActiveTab('addUser')}
                    >
                      Add User
                    </button>
                    <button
                      type="button"
                      className={`sidebar-btn ${activeTab === 'manageUsers' ? 'active' : ''}`}
                      onClick={() => setActiveTab('manageUsers')}
                    >
                      Manage Users
                    </button>
                  </>
                )}
              </nav>
              <button type="button" className="sidebar-btn sidebar-logout" onClick={handleLogout}>
                Log out
              </button>
            </>
          ) : (
            <span className="sidebar-login-label">Sign in to continue</span>
          )}
        </aside>

        <main className="app-main">
          {user ? (
            <>
              <div className="main-user-bar">
                Logged in as <strong>{user.username}</strong>
                {' · '}
                <button type="button" className="link-button" onClick={handleLogout}>
                  Log out
                </button>
                {pendingJobCount > 0 && (
                  <span className="pending-jobs-hint" style={{ marginLeft: '0.75rem', color: '#0A509E', fontSize: '0.875rem' }}>
                    {pendingJobCount} background job{pendingJobCount !== 1 ? 's' : ''} running — safe to log out; results will appear in Downloads when finished.
                  </span>
                )}
              </div>
              {activeTab === 'services' && (
                <IcrForm
                  user={user}
                  displayServiceIds={displayServiceIds}
                  altTextConfig={altTextConfig}
                  onRefreshDownloads={() => setDownloadsRefresh((k) => k + 1)}
                />
              )}
              {activeTab === 'downloads' && <DownloadsTab refreshKey={downloadsRefresh} />}
              {activeTab === 'layoutVisualization' && (
                <Suspense fallback={<p className="layout-viz-loading">Loading layout visualization…</p>}>
                  <LayoutVisualizationTab refreshKey={downloadsRefresh} />
                </Suspense>
              )}
              {activeTab === 'jobs' && <JobsTab isAdmin={!!isAdmin} />}
              {activeTab === 'addUser' && isAdmin && (
                <section className="admin-section">
                  <h2>Add User</h2>
                  <AddUserForm
                    onSuccess={() => {
                      setAdminMessage('User created.');
                      setTimeout(() => setAdminMessage(null), 3000);
                    }}
                    onError={(msg) => setAdminMessage(msg)}
                  />
                  {adminMessage && (
                    <div
                      className="admin-message"
                      style={{
                        marginTop: '1rem',
                        padding: '0.75rem',
                        borderRadius: '6px',
                        border: '1px solid',
                        ...(adminMessage.startsWith('User created') ? { color: '#005B50', background: 'rgba(0, 91, 80, 0.12)', borderColor: '#005B50' } : { color: '#C04829', background: 'rgba(192, 72, 41, 0.12)', borderColor: '#C04829' }),
                      }}
                    >
                      {adminMessage}
                    </div>
                  )}
                </section>
              )}
              {activeTab === 'manageUsers' && isAdmin && (
                <ManageUsers
                  onRefresh={() => {
                    fetch('/api/me', { credentials: 'include' })
                      .then((res) => (res.ok ? res.json() : null))
                      .then((data) => {
                        if (data) setUser({ username: data.username, userId: data.userId, roles: data.roles || [], services: data.services || [] });
                      })
                      .catch((e) => console.error('Error refreshing user data:', e));
                  }}
                />
              )}
            </>
          ) : (
            <>
              <LoginForm onSuccess={handleLoginSuccess} onError={setLoginError} />
              {loginError && (
                <div className="login-error" style={{ marginTop: '1rem', padding: '0.75rem', color: '#C04829', background: 'rgba(192, 72, 41, 0.12)', border: '1px solid #C04829', borderRadius: '6px' }}>
                  {loginError}
                </div>
              )}
            </>
          )}
        </main>
      </div>
    );
  } catch (error) {
    console.error('App rendering error:', error);
    return (
      <div className="app app-with-sidebar">
        <aside className="app-sidebar">
          <h1 className="sidebar-brand">AURA OCR</h1>
        </aside>
        <main className="app-main">
          <div className="card form-card" style={{ color: '#C04829' }}>
            <h2>Error</h2>
            <p>An error occurred while rendering the application.</p>
            <p style={{ fontSize: '0.875rem', marginTop: '0.5rem' }}>{error.message}</p>
            <button onClick={() => window.location.reload()} style={{ marginTop: '1rem', padding: '0.5rem 1rem' }}>
              Reload Page
            </button>
          </div>
        </main>
      </div>
    );
  }
}
