import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import WeeklyPanel from "../../src/features/weekly-report/WeeklyPanel";
import "../../src/styles.css";
import "../../src/storybook.css";
document.documentElement.dataset.theme = matchMedia("(prefers-color-scheme: dark)").matches
  ? "dark"
  : "light";
createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <div className="app">
      <nav className="feature-nav">
        <WeeklyPanel />
      </nav>
    </div>
  </StrictMode>,
);
