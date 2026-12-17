import { Component, Input, OnInit, signal } from "@angular/core";
import { FormsModule } from "@angular/forms";

interface AuditEvent {
  id: string;
  request: string;
  policy: string;
  event: string;
  phase: string;
  actor: string;
  occurredAt: string;
}

@Component({
  selector: "grant-audit",
  imports: [FormsModule],
  templateUrl: "./audit-panel.html",
})
export class AuditPanel implements OnInit {
  @Input({ required: true }) load!: (path: string) => Promise<Response>;
  readonly events = signal<AuditEvent[]>([]);
  readonly busy = signal(false);
  readonly message = signal("");
  phase = "";
  request = "";
  after = "";
  before = "";
  private revision = 0;

  ngOnInit() {
    void this.refresh();
  }

  private query(format = "json") {
    const parameters = new URLSearchParams({ format });
    if (this.phase) parameters.set("phase", this.phase);
    if (this.request.trim()) parameters.set("request", this.request.trim());
    if (this.after) parameters.set("after", new Date(this.after).toISOString());
    if (this.before)
      parameters.set("before", new Date(this.before).toISOString());
    return "/v1/audit?" + parameters;
  }

  async refresh() {
    const revision = ++this.revision;
    this.busy.set(true);
    this.message.set("");
    try {
      const result = await (await this.load(this.query())).json();
      if (revision !== this.revision) return;
      this.events.set(result.events);
      if (result.truncated)
        this.message.set(
          "Showing the latest 200 events. Narrow the filters to view older events.",
        );
    } catch {
      this.message.set("Audit history is unavailable. Please retry.");
    } finally {
      if (revision === this.revision) this.busy.set(false);
    }
  }

  async export() {
    this.busy.set(true);
    try {
      const blob = await (await this.load(this.query("csv"))).blob();
      const url = URL.createObjectURL(blob);
      const link = document.createElement("a");
      link.href = url;
      link.download = "grantlapse-audit.csv";
      link.click();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
    } catch {
      this.message.set("Export unavailable. Narrow the filters and retry.");
    } finally {
      this.busy.set(false);
    }
  }
}
