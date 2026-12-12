"use client";

import {
  createContext,
  useContext,
  useMemo,
  useState,
  type ReactNode,
} from "react";
import { ObservabilityDrawer } from "@/components/ObservabilityDrawer";
import type { ScanVerifyResponseDto } from "@/lib/schemas";

interface ObservabilityContextValue {
  enableAi: boolean;
  setEnableAi: (enabled: boolean) => void;
  lastResult: ScanVerifyResponseDto | null;
  setLastResult: (result: ScanVerifyResponseDto | null) => void;
  openDrawer: () => void;
  closeDrawer: () => void;
}

const ObservabilityContext = createContext<ObservabilityContextValue | null>(
  null
);

export function ObservabilityProvider({ children }: { children: ReactNode }) {
  const [enableAi, setEnableAi] = useState(true);
  const [lastResult, setLastResult] = useState<ScanVerifyResponseDto | null>(
    null
  );
  const [drawerOpen, setDrawerOpen] = useState(false);

  const value = useMemo<ObservabilityContextValue>(
    () => ({
      enableAi,
      setEnableAi,
      lastResult,
      setLastResult,
      openDrawer: () => setDrawerOpen(true),
      closeDrawer: () => setDrawerOpen(false),
    }),
    [enableAi, lastResult]
  );

  return (
    <ObservabilityContext.Provider value={value}>
      {children}
      <ObservabilityDrawer
        open={drawerOpen}
        onClose={() => setDrawerOpen(false)}
        enableAi={enableAi}
        onToggleAi={setEnableAi}
        result={lastResult}
      />
    </ObservabilityContext.Provider>
  );
}

export function useObservability(): ObservabilityContextValue {
  const ctx = useContext(ObservabilityContext);
  if (!ctx) {
    throw new Error("useObservability must be used within ObservabilityProvider");
  }
  return ctx;
}
