import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import GrowthPanel from "../../src/features/growth/GrowthPanel";
import "../../src/styles.css";
import "../../src/storybook.css";

document.documentElement.dataset.theme = matchMedia("(prefers-color-scheme: dark)").matches
  ? "dark"
  : "light";

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <div className="app">
      <header className="topbar">
        <div className="brand">
          <h1>咪记</h1>
          <p>记录生活的小小进步</p>
        </div>
        <nav className="feature-nav">
          <GrowthPanel />
        </nav>
      </header>
    </div>
  </StrictMode>,
);
