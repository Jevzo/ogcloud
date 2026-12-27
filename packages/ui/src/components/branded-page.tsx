import type { ReactNode } from "react";
import mascot from "../assets/mascot-256.png";
import { cn } from "../lib/cn.ts";
import { Card } from "./layout.tsx";

/** Beside the name or a title, so it says nothing to a screen reader; the class gives its size. */
export function Mascot({ className }: { className: string }) {
  return <img src={mascot} alt="" className={className} />;
}

/** A page that stands alone, such as the sign-in or the first setup: the mascot, the wordmark, one card. */
export function BrandedPage({
  className,
  children,
}: {
  /** Sizes the card; the sign-in's is narrow. */
  className?: string;
  children: ReactNode;
}) {
  return (
    <main className="flex min-h-screen flex-col items-center justify-center gap-6 p-6">
      <div className="flex items-center gap-3">
        <Mascot className="size-14" />
        <span className="text-wordmark-large">OgCloud</span>
      </div>
      <Card className={cn("w-full max-w-branded p-6", className)}>
        {children}
      </Card>
    </main>
  );
}
