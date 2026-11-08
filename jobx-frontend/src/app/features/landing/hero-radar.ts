import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  afterNextRender,
  inject,
  signal,
  viewChild,
  viewChildren,
} from '@angular/core';
import { BLIPS, Blip, CATCHES } from './landing-data';
import { countUp, prefersReducedMotion } from './motion';

const SWEEP_MS = 6000;

/**
 * The hero's radar: a sweep passes over sample boards and, every other turn,
 * "catches" a new posting and scores it. Decorative (aria-hidden) and fully
 * sample data. The sweep and blip highlights are written straight to the DOM
 * from requestAnimationFrame, so no change detection runs per frame; only the
 * catch card goes through signals, a few times a minute.
 */
@Component({
  selector: 'app-lp-radar',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="lp-radar" aria-hidden="true">
      <div class="lp-ring" style="inset: 0"></div>
      <div class="lp-ring" style="inset: 12.5%"></div>
      <div class="lp-ring" style="inset: 25%"></div>
      <div class="lp-ring" style="inset: 37.5%"></div>
      <div class="lp-axis" style="left: 0; right: 0; top: 50%; height: 1px"></div>
      <div class="lp-axis" style="top: 0; bottom: 0; left: 50%; width: 1px"></div>
      <div class="lp-sweep" #sweep></div>
      <div class="lp-core">X</div>

      @for (b of blips; track b.label; let i = $index) {
        <div
          #blip
          class="lp-blip"
          [class.new]="caughtIndex() === i"
          [style.left.%]="pos(b).left"
          [style.top.%]="pos(b).top"
        >
          <i></i><span>{{ b.label }}</span>
        </div>
      }

      <div
        class="lp-catch"
        [class.show]="catchShown()"
        [style.left]="catchLeft()"
        [style.top]="catchTop()"
      >
        <div class="lp-catch-tag">SAMPLE · JUST FOUND</div>
        <b>{{ catchTitle() }}</b>
        <small>{{ catchMeta() }}</small>
        <div class="lp-meter">
          <div class="lp-meter-bar"><i [style.width.%]="catchBar()"></i></div>
          <span class="lp-meter-num">{{ catchScore() }}</span>
        </div>
      </div>
    </div>
  `,
})
export class HeroRadar {
  protected readonly blips = BLIPS;

  private readonly sweep = viewChild.required<ElementRef<HTMLElement>>('sweep');
  private readonly blipEls = viewChildren<ElementRef<HTMLElement>>('blip');

  protected readonly caughtIndex = signal(-1);
  protected readonly catchShown = signal(false);
  protected readonly catchTitle = signal('');
  protected readonly catchMeta = signal('');
  protected readonly catchScore = signal(0);
  protected readonly catchBar = signal(0);
  protected readonly catchLeft = signal('0');
  protected readonly catchTop = signal('0');

  private catchCount = 0;
  private readonly timers = new Set<ReturnType<typeof setTimeout>>();

  constructor() {
    let frameId = 0;
    afterNextRender(() => {
      if (prefersReducedMotion()) {
        this.showCatch(1);
        return;
      }
      let last = -1;
      let rounds = 0;
      let target = 1;
      const frame = (t: number) => {
        const angle = ((t % SWEEP_MS) / SWEEP_MS) * 360;
        this.sweep().nativeElement.style.transform = `rotate(${angle}deg)`;
        if (angle < last) {
          rounds++;
          if (rounds % 2 === 0) target = Math.floor(Math.random() * this.blips.length);
        }
        this.blips.forEach((b, i) => {
          const passed =
            last <= angle ? b.angle > last && b.angle <= angle : b.angle > last || b.angle <= angle;
          if (!passed) return;
          const el = this.blipEls()[i]?.nativeElement;
          el?.classList.add('lit');
          this.later(() => el?.classList.remove('lit'), 120);
          if (i === target && rounds % 2 === 0 && i !== this.caughtIndex()) this.showCatch(i);
        });
        last = angle;
        frameId = requestAnimationFrame(frame);
      };
      frameId = requestAnimationFrame(frame);
    });

    inject(DestroyRef).onDestroy(() => {
      cancelAnimationFrame(frameId);
      this.timers.forEach(clearTimeout);
    });
  }

  protected pos(b: Blip): { left: number; top: number } {
    const rad = ((b.angle - 90) * Math.PI) / 180;
    return { left: 50 + Math.cos(rad) * b.r * 50, top: 50 + Math.sin(rad) * b.r * 50 };
  }

  private showCatch(i: number): void {
    const c = CATCHES[this.catchCount++ % CATCHES.length];
    const { left, top } = this.pos(this.blips[i]);
    this.catchShown.set(false);
    this.caughtIndex.set(i);
    this.later(() => {
      this.catchLeft.set(left > 50 ? `calc(${left}% - 280px)` : `calc(${left}% + 20px)`);
      this.catchTop.set(`calc(${Math.min(Math.max(top, 8), 70)}% - 20px)`);
      this.catchTitle.set(c.title);
      this.catchMeta.set(c.meta);
      this.catchBar.set(0);
      this.catchShown.set(true);
      countUp(0, c.score, 900, (v) => this.catchScore.set(v));
      this.later(() => this.catchBar.set(c.score), 40);
    }, 250);
  }

  /** A timeout that forgets itself once fired, so the pending set never grows. */
  private later(fn: () => void, ms: number): void {
    const id = setTimeout(() => {
      this.timers.delete(id);
      fn();
    }, ms);
    this.timers.add(id);
  }
}
