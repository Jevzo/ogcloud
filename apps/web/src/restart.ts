interface Restart<R> {
  /** Whether maintenance is on already. */
  maintenance: boolean;
  startMaintenance: () => Promise<unknown>;
  restart: () => Promise<R>;
  /** Called when the restart was refused after maintenance had started, which stays on. */
  onKept: () => void;
}

/** Restarts servers, which the API does only in maintenance: that starts first where it is off. */
export async function restartInMaintenance<R>({
  maintenance,
  startMaintenance,
  restart,
  onKept,
}: Restart<R>): Promise<R> {
  if (maintenance) return restart();
  await startMaintenance();
  try {
    return await restart();
  } catch (error) {
    onKept();
    throw error;
  }
}
