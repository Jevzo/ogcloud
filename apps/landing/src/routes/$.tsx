import { createFileRoute } from "@tanstack/react-router";
import { NotFound } from "../parts/not-found.tsx";

/** Every address without a page. */
export const Route = createFileRoute("/$")({ component: NotFound });
