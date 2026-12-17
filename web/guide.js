export const repository = "https://github.com/ahmershahdev/grantlapse";
export const summary =
  "An open-source Kubernetes project for temporary database access. Explore the resource model and follow the PostgreSQL implementation.";
export const resources = [
  [
    "DatabaseServer",
    "Where access lives",
    "Identifies the database engine and endpoint. The administrator credential is referenced by the name of a Secret in the same namespace.",
  ],
  [
    "AccessPolicy",
    "Who can ask",
    "Names the requesters, approvers, existing database role and maximum grant duration. A request refers to this policy by name.",
  ],
  [
    "AccessRequest",
    "Why and for how long",
    "Records the policy, duration and reason for one request. Its status tracks the access lifecycle.",
  ],
];
export const example = `apiVersion: grantlapse.ahmershah.dev/v1alpha1
kind: AccessRequest
metadata:
  name: quarterly-review
spec:
  policyRef: reporting-reader
  durationMinutes: 60
  reason: Verify the quarterly report`;

export function plainGuide(origin) {
  return `# GrantLapse\n\n> ${summary}\n\n${resources.map(([kind, , body]) => "## " + kind + "\n\n" + body).join("\n\n")}\n\n## Request example\n\n\`\`\`yaml\n${example}\n\`\`\`\n\nResource guide: ${origin}/guide\nSource: ${repository}\n`;
}
