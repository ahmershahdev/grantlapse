import { Component, signal } from "@angular/core";
import { bootstrapApplication } from "@angular/platform-browser";
import { openSession } from "./session";

@Component({
  selector: "grant-workspace",
  template: `
    <header>
      <a class="brand" href="/"><img src="logo.svg" alt="" /> GrantLapse</a>
    </header>
    <main class="welcome">
      <p class="eyebrow">Access workspace</p>
      <h1>Access that <em>ends.</em></h1>
      <p role="status">{{ status() }}</p>
    </main>
  `,
})
class Workspace {
  readonly status = signal("Connecting to GrantLapse…");
  constructor() {
    void openSession().then(
      (session) =>
        this.status.set(
          session
            ? "Identity provider available."
            : "Identity provider is not configured.",
        ),
      () => this.status.set("Connection unavailable."),
    );
  }
}

void bootstrapApplication(Workspace);
