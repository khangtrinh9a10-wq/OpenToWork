"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import {
  ShieldCheck,
  BookOpen,
  ScanSearch,
} from "lucide-react";
import { cn } from "@/lib/utils";

export function AppHeader() {
  const pathname = usePathname();

  return (
    <header className="sticky top-0 z-30 h-14 border-b border-[#1f1b16]/10 bg-[#f7f4ee]/95 backdrop-blur-sm">
      <div className="mx-auto flex h-full max-w-3xl items-center justify-between gap-2 px-3 sm:px-6">
        <Link
          href="/"
          className="flex shrink-0 items-center gap-2 whitespace-nowrap rounded-md text-[#1f1b16] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1d4ed8]"
        >
          <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg bg-[#1d4ed8] text-[#fdfbf7]">
            <ShieldCheck className="h-4 w-4" strokeWidth={1.75} />
          </span>
          <span className="text-[14px] font-semibold leading-none tracking-tight sm:text-[16px]">
            DonateGuard VN
          </span>
        </Link>

        <nav
          className="flex shrink-0 items-center gap-1 sm:gap-2"
          aria-label="Điều hướng chính"
        >
          <Link
            href="/"
            className={cn(
              "inline-flex h-9 items-center gap-1.5 whitespace-nowrap rounded-lg px-2 text-[13px] font-medium transition-colors duration-150 ease-calm sm:px-2.5 sm:text-[14px]",
              pathname === "/"
                ? "bg-[#efe9df] text-[#1f1b16]"
                : "text-[#5e554a] hover:bg-[#efe9df]/60 hover:text-[#1f1b16]"
            )}
          >
            <ScanSearch
              className="hidden h-4 w-4 text-[#7b7266] sm:block"
              strokeWidth={1.5}
            />
            <span>Kiểm tra</span>
          </Link>

          <Link
            href="/directory"
            className={cn(
              "inline-flex h-9 items-center gap-1.5 whitespace-nowrap rounded-lg px-2 text-[13px] font-medium transition-colors duration-150 ease-calm sm:px-2.5 sm:text-[14px]",
              pathname === "/directory"
                ? "bg-[#efe9df] text-[#1f1b16]"
                : "text-[#5e554a] hover:bg-[#efe9df]/60 hover:text-[#1f1b16]"
            )}
          >
            <BookOpen
              className="hidden h-4 w-4 text-[#7b7266] sm:block"
              strokeWidth={1.5}
            />
            <span className="hidden sm:inline">Kho chính thống</span>
            <span className="sm:hidden">Danh mục</span>
          </Link>
        </nav>
      </div>
    </header>
  );
}

