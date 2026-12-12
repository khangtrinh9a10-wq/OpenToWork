"use client";

import {
  createContext,
  useContext,
  useMemo,
  useState,
  type ReactNode,
} from "react";
import type { ScanVerifyResponseDto } from "@/lib/schemas";

interface ObservabilityContextValue {
  enableAi: boolean;
  setEnableAi: (enabled: boolean) => void;
  lastResult: ScanVerifyResponseDto | null;
  setLastResult: (result: ScanVerifyResponseDto | null) => void;
}

const ObservabilityContext = createContext<ObservabilityContextValue | null>(
  null
);

export function ObservabilityProvider({ children }: { children: ReactNode }) {
  const [enableAi, setEnableAi] = useState(false);
  const [lastResult, setLastResult] = useState<ScanVerifyResponseDto | null>(
    null
  );

  const value = useMemo<ObservabilityContextValue>(
    () => ({
      enableAi,
      setEnableAi,
      lastResult,
      setLastResult,
    }),
    [enableAi, lastResult]
  );

  return (
    <ObservabilityContext.Provider value={value}>
      {children}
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
