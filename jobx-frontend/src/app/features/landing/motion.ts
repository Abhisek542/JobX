/** True when the visitor asked the OS for less motion; animations then jump to their end state. */
export function prefersReducedMotion(): boolean {
  return typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;
}

/**
 * Ease-out count from → to, reporting each step. Jumps straight there under
 * reduced motion. Returns a cancel function so a newer count can stop an
 * older one instead of the two fighting over the same number.
 */
export function countUp(
  from: number,
  to: number,
  ms: number,
  onStep: (v: number) => void,
): () => void {
  let frame = 0;
  if (prefersReducedMotion()) {
    onStep(to);
    return () => undefined;
  }
  const t0 = performance.now();
  const step = (now: number) => {
    const p = Math.min(1, (now - t0) / ms);
    const e = 1 - Math.pow(1 - p, 3);
    onStep(Math.round(from + (to - from) * e));
    if (p < 1) frame = requestAnimationFrame(step);
  };
  frame = requestAnimationFrame(step);
  return () => cancelAnimationFrame(frame);
}
