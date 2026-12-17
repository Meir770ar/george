/** George: one soft shape, two eyes and a feeler, in the colour of the text around him.
 *  With `alive` he blinks, looks about and sways his feeler (all in styles.css).
 *  The same drawing is in brand/george.svg. */
export function George({ size, alive = false }: { size: number; alive?: boolean }) {
  return (
    <svg className={"george" + (alive ? " alive" : "")} width={size} height={size} viewBox="0 0 100 100" role="img" aria-label="George">
      <g className="g-feeler">
        <path d="M50 32C49 22 51 15 58 10" fill="none" stroke="currentColor" strokeWidth="6" strokeLinecap="round" />
        <circle cx="61" cy="10" r="7" fill="currentColor" />
      </g>
      <path d="M50 26C75 26 91 41 91 61C91 81 76 89 50 89S9 81 9 61C9 41 25 26 50 26Z" fill="currentColor" />
      <g className="g-look">
        <g className="g-eyes">
          <ellipse cx="42" cy="57" rx="5.4" ry="9" transform="rotate(6 42 57)" />
          <ellipse cx="65" cy="57" rx="5.4" ry="9" transform="rotate(6 65 57)" />
        </g>
      </g>
    </svg>
  );
}
