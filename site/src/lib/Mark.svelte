<script>
	/** Estuary's mark (the app's launcher icon): the glyph on its orange tile. */
	let { size = 72 } = $props();
	// The gradient's id, unique per mark on the page.
	const uid = $props.id();
</script>

<svg width={size} height={size} viewBox="0 0 72 72" aria-hidden="true">
	<defs>
		<linearGradient id="estuary-tile-{uid}" x1="0" y1="0" x2="1" y2="1">
			<stop offset="0" stop-color="#ffa04a" />
			<stop offset="1" stop-color="#e4500e" />
		</linearGradient>
	</defs>
	<rect width="72" height="72" rx="21.6" fill="url(#estuary-tile-{uid})" />
	<g transform="translate(-18 -18)">
		<path
			d="M35.5,72.5 C44,66.5 49,52 54,35.5 C59,52 64,66.5 72.5,72.5"
			fill="none"
			stroke="#fff"
			stroke-width="7"
			stroke-linecap="round"
			stroke-linejoin="round"
		/>
		<path d="M49.5,67.5 a4.5,4.5 0,1 1,9 0 a4.5,4.5 0,1 1,-9 0 Z" fill="#fff" />
	</g>
</svg>
