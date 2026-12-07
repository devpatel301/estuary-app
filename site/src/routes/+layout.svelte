<script>
	import Mark from '#lib/Mark.svelte';

	let { children } = $props();
</script>

<header>
	<a class="brand" href="/">
		<Mark size={32} />
		<span>Estuary</span>
	</a>
</header>

<main>
	{@render children()}
</main>

<footer>
	<nav>
		<a href="/privacy">Privacy policy</a>
		<span aria-hidden="true">·</span>
		<a href="mailto:contact@sanyamseac.rf.gd">contact@sanyamseac.rf.gd</a>
	</nav>
	<p>Estuary is not affiliated with WhatsApp, Meta or the Matrix.org Foundation.</p>
</footer>

<style>
	:global(:root) {
		--orange: #f26b1d;
		--text: #1f1b18;
		--muted: #6b625c;
		--surface: #fffaf6;
		--card: #ffffff;
		--line: #eee3da;
		color-scheme: light dark;
	}

	@media (prefers-color-scheme: dark) {
		:global(:root) {
			--orange: #ff9a5c;
			--text: #f3ece6;
			--muted: #b3a79e;
			--surface: #17120f;
			--card: #221b17;
			--line: #3a2f28;
		}
	}

	:global(body) {
		margin: 0;
		background: var(--surface);
		color: var(--text);
		font:
			17px/1.6 system-ui,
			-apple-system,
			'Segoe UI',
			Roboto,
			sans-serif;
	}

	:global(a) {
		color: var(--orange);
	}

	header,
	main,
	footer {
		max-width: 44rem;
		margin: 0 auto;
		padding: 0 1.25rem;
	}

	header {
		padding-top: 1.25rem;
	}

	.brand {
		display: inline-flex;
		align-items: center;
		gap: 0.6rem;
		color: inherit;
		text-decoration: none;
		font-weight: 600;
		font-size: 1.1rem;
	}

	main {
		padding-bottom: 3rem;
	}

	footer {
		border-top: 1px solid var(--line);
		padding-top: 1.25rem;
		padding-bottom: 2rem;
		color: var(--muted);
		font-size: 0.9rem;
	}

	footer nav {
		display: flex;
		flex-wrap: wrap;
		gap: 0.5rem;
	}

	footer p {
		margin: 0.5rem 0 0;
	}
</style>
