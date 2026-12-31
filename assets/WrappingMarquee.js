/**
 * First letter of the text decides its direction: Hebrew, Arabic, Persian (RTL) or Latin/other (LTR)
 *
 * @param {string} text
 * @returns {'rtl' | 'ltr' | null} null when the text has no letters
 */
function getTextDirection(text) {
  const firstLetter = /[A-Za-z\u00C0-\u024F\u0400-\u04FF\u0590-\u08FF\uFB1D-\uFDFF\uFE70-\uFEFF]/.exec(text || '')
  if (!firstLetter) return null
  return /[\u0590-\u08FF\uFB1D-\uFDFF\uFE70-\uFEFF]/.test(firstLetter[0]) ? 'rtl' : 'ltr'
}

class WrappingMarquee {
  #scrollDelay = 2000
  #scrollSpeed = 30

  /**
   * @param {HTMLElement} el
   */
  constructor(el) {
    this.el = el
    /** @type {HTMLElement} */
    this.pEl = el?.firstElementChild

    this.innerText = ''
    this.isScrolling = false
    // RTL text scrolls right and fades on the left
    this.isRtl = false

    /** @type {NodeJS.Timeout} */
    this.timer = null
    /** @type {number} */
    this.animationId = null
  }

  /**
   * Transparent gradient mask shown when text is scrolling left and overflowing right
   *
   * @param {boolean} showLeft
   */
  setMask(showLeft) {
    if (!this.el) return
    const angle = this.isRtl ? 270 : 90
    this.el.style.maskImage = showLeft ? `linear-gradient(${angle}deg, transparent 0%, #fff 10%, #000 90%, transparent)` : `linear-gradient(${angle}deg, #000 90%, transparent)`
  }

  startScroll() {
    if (this.isScrolling) {
      console.warn('Already scrolling')
      return
    }

    this.isScrolling = true
    this.setMask(true)

    let textScrollAmount = this.el.scrollWidth
    this.pEl.textContent = this.innerText + '\u00A0'.repeat(15) // \u00A0 = non-breaking space
    let totalScrollAmount = this.el.scrollWidth
    let scrollDuration = totalScrollAmount * this.#scrollSpeed

    this.pEl.textContent = this.pEl.textContent + this.innerText

    let done = false
    let start, previousTimeStamp

    const step = (timeStamp) => {
      if (start === undefined) {
        start = timeStamp
      }
      const elapsed = timeStamp - start

      if (this.isScrolling && previousTimeStamp !== timeStamp) {
        const amountToMove = Math.min((elapsed / scrollDuration) * totalScrollAmount, totalScrollAmount)
        // RTL text overflows to the left, so it scrolls right to reveal its end
        const offsetX = this.isRtl ? amountToMove : -amountToMove
        this.pEl.style.transform = `translateX(${offsetX}px)`
        if (amountToMove === totalScrollAmount) done = true
        if (amountToMove > textScrollAmount) this.setMask(false)
      }

      if (!this.isScrolling || done) {
        // canceled or done
        this.isScrolling = false
        this.pEl.style.transform = 'translateX(0px)'
        this.pEl.innerText = this.innerText
        this.setMask(false)
        if (done) {
          this.startTimer()
        }
      } else if (elapsed < scrollDuration) {
        // step
        previousTimeStamp = timeStamp
        this.animationId = window.requestAnimationFrame(step)
      }
    }
    this.animationId = window.requestAnimationFrame(step)
  }

  startTimer() {
    clearTimeout(this.timer)
    this.timer = setTimeout(() => {
      this.startScroll()
    }, this.#scrollDelay)
  }

  reset() {
    clearTimeout(this.timer)
    this.timer = null
    this.isScrolling = false
    window.cancelAnimationFrame(this.animationId)
  }

  /**
   * Initialize and start marquee if text overflows container
   * resets the marquee if already active
   *
   * @param {string} innerText
   */
  init(innerText) {
    if (!this.el || !this.pEl) return

    this.reset()

    this.innerText = innerText
    this.pEl.innerText = innerText
    this.pEl.style.transform = 'translateX(0px)'

    // Set on the wrapper before measuring, so LTR titles overflow to the right in an RTL page
    this.el.removeAttribute('dir')
    const textDirection = document.documentElement.dir === 'rtl' ? getTextDirection(innerText) : null
    if (textDirection) this.el.dir = textDirection

    if (this.el.scrollWidth > this.el.clientWidth) {
      this.isRtl = getComputedStyle(this.el).direction === 'rtl'
      this.setMask(false)
      this.startTimer()
    } else {
      // Text fits, align it with the page
      this.el.removeAttribute('dir')
      this.isRtl = false
      this.el.style.maskImage = ''
    }
  }
}
export default WrappingMarquee
