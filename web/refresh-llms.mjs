import { writeFileSync } from "node:fs";
import { llmsIndex, plainGuide } from "./guide.js";
import { defaultOrigin } from "./site-config.js";

writeFileSync(
  new URL("../llms.txt", import.meta.url),
  llmsIndex(defaultOrigin),
);
writeFileSync(
  new URL("../llms-full.txt", import.meta.url),
  plainGuide(defaultOrigin),
);
