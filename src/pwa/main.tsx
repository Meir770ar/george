import React from "react";
import ReactDOM from "react-dom/client";
import { App } from "./App";
import "./pwa.css";

// Installable: the worker passes everything through (sw.js).
if ("serviceWorker" in navigator) void navigator.serviceWorker.register("/sw.js").catch(() => {});

ReactDOM.createRoot(document.getElementById("root")!).render(
  <React.StrictMode>
    <App />
  </React.StrictMode>,
);
