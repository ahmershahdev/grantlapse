import { Component, computed, OnDestroy, OnInit, signal } from "@angular/core";
import { FormsModule } from "@angular/forms";
import { bootstrapApplication } from "@angular/platform-browser";
import { User, UserManager } from "oidc-client-ts";
import { openSession } from "./session";
import { AuditPanel } from "./audit-panel";

interface Policy {
  name: string;
  server: string;
  role: string;
  maxDurationMinutes: number;
}
interface Access {
  name: string;
  uid: string;
  resourceVersion: string;
  requester: string;
  policy: string;
  reason: string;
  durationMinutes: number;
  emergency: boolean;
  phase: string;
  expiresAt: string | null;
  credentialSecret: string | null;
  actions: string[];
}
interface Dashboard {
  username: string;
  policies: Policy[];
  requests: Access[];
  auditAvailable?: boolean;
}
interface Credential {
  username: string;
  password: string;
  engine: string;
  host: string;
  port: number;
  database: string;
  expiresAt: string;
}

@Component({
  selector: "grant-workspace",
  imports: [FormsModule, AuditPanel],
  templateUrl: "./workspace.html",
})
class Workspace implements OnInit, OnDestroy {
  readonly ready = signal(false);
  readonly configured = signal(false);
  readonly data = signal<Dashboard | null>(null);
  readonly message = signal("");
  readonly busy = signal(false);
  readonly now = signal(Date.now());
  readonly credentials = signal<Credential | null>(null);
  readonly revealedFor = signal<string | null>(null);
  readonly loadAudit = (path: string) => this.api(path);
  readonly sections = computed(() => {
    const data = this.data();
    if (!data) return [];
    const mine = data.requests.filter((r) => r.requester === data.username);
    const review = data.requests.filter((r) => r.requester !== data.username);
    return [
      { name: "My access", requests: mine },
      ...(review.length ? [{ name: "Review requests", requests: review }] : []),
    ];
  });
  policy = "";
  duration = 15;
  reason = "";
  emergency = false;
  private manager?: UserManager;
  private user?: User;
  private timer?: ReturnType<typeof setInterval>;
  private credentialTimer?: ReturnType<typeof setTimeout>;
  private credentialRevision = 0;
  private revision = 0;
  private requestId = crypto.randomUUID();

  async ngOnInit() {
    try {
      this.manager = await openSession();
      if (!this.manager) return;
      this.manager.events.addAccessTokenExpired(() => {
        this.clear();
        this.message.set("Session ended. Sign in again.");
      });
      this.configured.set(true);
      if (new URLSearchParams(location.search).has("state")) {
        this.user = await this.manager.signinRedirectCallback();
        history.replaceState(null, "", "/dashboard/");
        await this.refresh();
      }
    } catch {
      history.replaceState(null, "", "/dashboard/");
      this.message.set("Unable to sign in. Please try again.");
    } finally {
      this.ready.set(true);
    }
    this.timer = setInterval(() => {
      this.now.set(Date.now());
      const credential = this.credentials();
      if (credential && Date.parse(credential.expiresAt) <= this.now())
        this.hideCredentials();
      if (
        this.user &&
        !document.hidden &&
        !this.busy() &&
        Math.floor(Date.now() / 1000) % 15 === 0
      )
        void this.refresh();
    }, 1000);
  }

  ngOnDestroy() {
    clearInterval(this.timer);
    this.hideCredentials();
  }

  async signIn() {
    try {
      await this.manager?.signinRedirect();
    } catch {
      this.message.set("Unable to reach the identity provider.");
    }
  }

  async signOut() {
    this.clear();
    await this.manager?.removeUser();
  }

  private clear() {
    this.user = undefined;
    this.data.set(null);
    this.reason = "";
    this.policy = "";
    this.requestId = crypto.randomUUID();
    this.hideCredentials();
    this.revision++;
  }

  private async api(path: string, body?: object) {
    if (!this.user?.id_token || this.user.expired) {
      this.clear();
      throw new Error("Session ended. Sign in again.");
    }
    const response = await fetch(path, {
      method: body ? "POST" : "GET",
      cache: "no-store",
      signal: AbortSignal.timeout(10000),
      headers: {
        Authorization: "Bearer " + this.user.id_token,
        ...(body ? { "Content-Type": "application/json" } : {}),
      },
      body: body ? JSON.stringify(body) : undefined,
    });
    if (response.status === 401) this.clear();
    if (!response.ok)
      throw new Error(
        response.status === 409
          ? "The request changed. Refresh and review it again."
          : response.status === 429
            ? "Too many requests. Please wait."
            : "Request could not be completed.",
      );
    return response;
  }

  async refresh() {
    const version = ++this.revision;
    try {
      const data: Dashboard = await (await this.api("/v1/dashboard")).json();
      if (version !== this.revision) return;
      this.data.set(data);
      if (
        this.revealedFor() &&
        !data.requests.some(
          (r) => r.uid === this.revealedFor() && r.phase === "Active",
        )
      )
        this.hideCredentials();
    } catch (error) {
      if (version === this.revision)
        this.message.set(
          error instanceof Error ? error.message : "Connection unavailable.",
        );
    }
  }

  async submit() {
    const selected = this.data()?.policies.find((p) => p.name === this.policy);
    if (
      this.busy() ||
      !selected ||
      !this.reason.trim() ||
      !Number.isInteger(this.duration) ||
      this.duration < 1 ||
      this.duration > selected.maxDurationMinutes
    )
      return;
    await this.mutate(
      "/v1/dashboard/requests",
      {
        id: this.requestId,
        policy: this.policy,
        reason: this.reason,
        durationMinutes: this.duration,
        emergency: this.emergency,
      },
      () => {
        this.reason = "";
        this.emergency = false;
        this.requestId = crypto.randomUUID();
      },
    );
  }

  async decide(request: Access, action: string) {
    if (this.busy() || !request.actions.includes(action)) return;
    if (action === "revoke" && this.revealedFor() === request.uid)
      this.hideCredentials();
    await this.mutate(
      "/v1/requests/" + encodeURIComponent(request.name) + "/decision",
      {
        uid: request.uid,
        resourceVersion: request.resourceVersion,
        action,
      },
    );
  }

  async reveal(request: Access) {
    if (this.busy() || !this.canReveal(request)) return;
    this.hideCredentials();
    const version = this.credentialRevision;
    this.busy.set(true);
    try {
      const value: Credential = await (
        await this.api(
          "/v1/requests/" +
            encodeURIComponent(request.name) +
            "/credential?uid=" +
            encodeURIComponent(request.uid),
        )
      ).json();
      if (
        version !== this.credentialRevision ||
        Date.parse(value.expiresAt) <= Date.now()
      )
        return;
      this.credentials.set(value);
      this.revealedFor.set(request.uid);
      this.credentialTimer = setTimeout(() => this.hideCredentials(), 30000);
    } catch {
      this.message.set("Credentials are unavailable. Refresh the request.");
    } finally {
      this.busy.set(false);
    }
  }

  hideCredentials() {
    clearTimeout(this.credentialTimer);
    this.credentialRevision++;
    this.credentials.set(null);
    this.revealedFor.set(null);
  }

  canReveal(request: Access) {
    return (
      request.phase === "Active" &&
      !!request.expiresAt &&
      Date.parse(request.expiresAt) > this.now()
    );
  }

  private async mutate(path: string, body: object, done?: () => void) {
    this.busy.set(true);
    this.revision++;
    this.message.set("");
    try {
      await this.api(path, body);
      done?.();
    } catch (error) {
      this.message.set(
        error instanceof Error ? error.message : "Connection unavailable.",
      );
    } finally {
      await this.refresh();
      this.busy.set(false);
    }
  }

  remaining(request: Access): string {
    if (!request.expiresAt || request.phase !== "Active") return "";
    const seconds = Math.max(
      0,
      Math.ceil((Date.parse(request.expiresAt) - this.now()) / 1000),
    );
    return Math.floor(seconds / 60) + "m " + (seconds % 60) + "s remaining";
  }

  get maxDuration() {
    return (
      this.data()?.policies.find((p) => p.name === this.policy)
        ?.maxDurationMinutes ?? 1
    );
  }
}

void bootstrapApplication(Workspace);
