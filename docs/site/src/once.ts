/**
 * Loads something the first time it is asked for. React's `use` finds the value in the promise from then on, so a page
 * whose loader waited for it renders in one go, and the router finds the heading an address leads to.
 */
export function once<T>(load: () => Promise<T>): () => Promise<T> {
  let loading: Promise<T> | undefined;
  return () => {
    if (loading) return loading;
    const promise = load();
    loading = promise;
    promise.then(
      (value) => Object.assign(promise, { status: "fulfilled", value }),
      // Whoever waits hears of it; the next one tries again.
      () => {
        loading = undefined;
      },
    );
    return promise;
  };
}
