import { useEffect, useState } from "react";
import { api, ApiError, type Staff, type User } from "../api";
import { ErrorLine } from "../components";
import { fmtDateTime } from "../format";

export default function StaffPage({ me }: { me: User }) {
  const [staff, setStaff] = useState<Staff[]>([]);
  const [form, setForm] = useState({ name: "", phone: "+91", password: "", role: "responder" as "responder" | "admin" });
  const [error, setError] = useState<string | null>(null);
  const [msg, setMsg] = useState<string | null>(null);

  const load = () => api.staff().then(setStaff).catch((e) => setError(String(e.message ?? e)));
  useEffect(() => {
    load();
  }, []);

  const run = async (fn: () => Promise<unknown>, ok: string) => {
    setError(null);
    setMsg(null);
    try {
      await fn();
      setMsg(ok);
      await load();
    } catch (e) {
      setError(e instanceof ApiError ? e.message : String(e));
    }
  };

  return (
    <main className="page">
      <h1>Staff</h1>
      <table className="table">
        <thead>
          <tr>
            <th>Name</th>
            <th>Phone</th>
            <th>Role</th>
            <th>Added</th>
            <th>Access</th>
          </tr>
        </thead>
        <tbody>
          {staff.map((s) => (
            <tr key={s.id}>
              <td>{s.name}</td>
              <td>{s.phone}</td>
              <td>{s.role}</td>
              <td>{fmtDateTime(s.created_at)}</td>
              <td>
                {s.id === me.id ? (
                  <span className="muted">you</span>
                ) : (
                  <button
                    className={s.disabled ? "secondary small" : "danger small"}
                    onClick={() => run(() => api.updateStaff(s.id, { disabled: !s.disabled }), s.disabled ? `${s.name} can sign in again.` : `${s.name} is blocked.`)}
                  >
                    {s.disabled ? "Enable" : "Disable"}
                  </button>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>

      <form
        className="card narrow"
        onSubmit={(e) => {
          e.preventDefault();
          run(() => api.createStaff(form), `Added ${form.name}.`).then(() => setForm({ ...form, name: "", phone: "+91", password: "" }));
        }}
      >
        <h2>Add staff member</h2>
        <label>
          Name
          <input value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} required />
        </label>
        <label>
          Phone (with country code)
          <input value={form.phone} onChange={(e) => setForm({ ...form, phone: e.target.value })} required pattern="\+[1-9][0-9]{7,14}" />
        </label>
        <label>
          Temporary password (8+ characters)
          <input type="password" value={form.password} onChange={(e) => setForm({ ...form, password: e.target.value })} required minLength={8} />
        </label>
        <label>
          Role
          <select value={form.role} onChange={(e) => setForm({ ...form, role: e.target.value as "responder" | "admin" })}>
            <option value="responder">Responder</option>
            <option value="admin">Admin</option>
          </select>
        </label>
        <button>Add</button>
        <ErrorLine error={error} />
        {msg && <p className="ok">{msg}</p>}
      </form>
    </main>
  );
}
