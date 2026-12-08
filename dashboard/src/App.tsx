import { useCallback, useEffect, useState } from "react";
import { api, ApiError, auth, type User } from "./api";
import { ErrorLine } from "./components";
import HistoryPage from "./pages/HistoryPage";
import LivePage from "./pages/LivePage";
import StaffPage from "./pages/StaffPage";
import StatsPage from "./pages/StatsPage";
import ZonesPage from "./pages/ZonesPage";

const PAGES = [
  { id: "live", label: "Live alerts" },
  { id: "history", label: "History" },
  { id: "zones", label: "Risk zones" },
  { id: "stats", label: "Statistics" },
  { id: "staff", label: "Staff", adminOnly: true },
] as const;
type PageId = (typeof PAGES)[number]["id"];

function currentPage(): PageId {
  const h = window.location.hash.replace("#/", "") as PageId;
  return PAGES.some((p) => p.id === h) ? h : "live";
}

function Login({ onLogin }: { onLogin: (u: User) => void }) {
  const [phone, setPhone] = useState("+91");
  const [password, setPassword] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const r = await api.login(phone.trim(), password);
      if (r.user.role === "tourist") {
        setError("This dashboard is for responders and admins. Tourists use the mobile app.");
        return;
      }
      auth.set(r.access_token);
      onLogin(r.user);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : String(err));
    } finally {
      setBusy(false);
    }
  };

  return (
    <main className="login">
      <form onSubmit={submit} className="card">
        <img className="login-logo" src="/logo.png" alt="" />
        <h1 className="brand-name">GuardianTour</h1>
        <p className="muted">Responder dashboard</p>
        <label>
          Phone number
          <input value={phone} onChange={(e) => setPhone(e.target.value)} autoComplete="username" inputMode="tel" required />
        </label>
        <label>
          Password
          <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="current-password" required />
        </label>
        <button disabled={busy}>{busy ? "Signing in…" : "Sign in"}</button>
        <ErrorLine error={error} />
      </form>
    </main>
  );
}

export default function App() {
  const [user, setUser] = useState<User | null>(null);
  const [checking, setChecking] = useState(!!auth.token);
  const [page, setPage] = useState<PageId>(currentPage);

  const logout = useCallback(() => {
    auth.set(null);
    setUser(null);
  }, []);

  useEffect(() => {
    auth.onUnauthorized(logout);
    const onHash = () => setPage(currentPage());
    window.addEventListener("hashchange", onHash);
    if (auth.token) {
      api
        .me()
        .then((u) => (u.role === "tourist" ? logout() : setUser(u)))
        .catch(logout)
        .finally(() => setChecking(false));
    }
    return () => window.removeEventListener("hashchange", onHash);
  }, [logout]);

  if (checking) return <p className="muted center">Loading…</p>;
  if (!user) return <Login onLogin={setUser} />;

  const visible = PAGES.filter((p) => !("adminOnly" in p) || user.role === "admin");
  return (
    <div className="app">
      <header className="topbar">
        <a className="brand" href="#/live" aria-label="GuardianTour home">
          <img src="/logo.png" alt="" />
          <span className="brand-text">
            <span className="brand-name">GuardianTour</span>
            <span className="brand-tag">Responder dashboard · Edge-AI · Mesh</span>
          </span>
        </a>
        <nav>
          {visible.map((p) => (
            <a key={p.id} href={`#/${p.id}`} aria-current={page === p.id ? "page" : undefined}>
              {p.label}
            </a>
          ))}
        </nav>
        <span className="who">
          {user.name} · {user.role}
          <button className="ghost" onClick={logout}>
            Sign out
          </button>
        </span>
      </header>
      {page === "live" && <LivePage me={user} />}
      {page === "history" && <HistoryPage me={user} />}
      {page === "zones" && <ZonesPage me={user} />}
      {page === "stats" && <StatsPage />}
      {page === "staff" && user.role === "admin" && <StaffPage me={user} />}
    </div>
  );
}
