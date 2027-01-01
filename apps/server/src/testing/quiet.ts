import { spyOn } from "bun:test";

// Structured logs would bury the test report.
spyOn(console, "info").mockImplementation(() => {});
