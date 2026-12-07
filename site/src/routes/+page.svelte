<script>
	import Mark from '#lib/Mark.svelte';

	const features = [
		{
			title: 'One inbox',
			text: 'Your Matrix rooms and WhatsApp chats together, with replies, reactions, media, polls and voice notes.'
		},
		{
			title: 'Straight to the source',
			text: 'Your phone talks directly to your Matrix homeserver and to WhatsApp. No bridges, no servers of ours in between.'
		},
		{
			title: 'Calls',
			text: 'Voice and video calls on both networks, with screen sharing.'
		},
		{
			title: 'Nothing sent to us',
			text: 'No analytics, no ads, no tracking. Your messages and keys stay on your phone.'
		}
	];
</script>

<svelte:head>
	<title>Estuary: Matrix and WhatsApp in one inbox</title>
	<meta
		name="description"
		content="Estuary is an Android app that brings your Matrix rooms and WhatsApp chats together in one inbox, without servers in between."
	/>
</svelte:head>

<section class="hero">
	<Mark size={96} />
	<h1>Estuary</h1>
	<p class="tagline">Matrix and WhatsApp, in one inbox.</p>
	<p class="lead">
		An Android app for all your chats: sign in to your Matrix accounts and link WhatsApp, and
		they all arrive in one place.
	</p>
	<p class="soon">Coming soon to Google Play</p>
</section>

<section class="features">
	{#each features as feature}
		<article>
			<h2>{feature.title}</h2>
			<p>{feature.text}</p>
		</article>
	{/each}
</section>

<style>
	.hero {
		text-align: center;
		padding: 3rem 0 2rem;
	}

	h1 {
		font-size: 2.6rem;
		line-height: 1.1;
		margin: 1rem 0 0.25rem;
	}

	.tagline {
		font-size: 1.3rem;
		font-weight: 600;
		color: var(--orange);
		margin: 0;
	}

	.lead {
		color: var(--muted);
		max-width: 32rem;
		margin: 1rem auto 0;
	}

	.soon {
		display: inline-block;
		margin-top: 1.5rem;
		padding: 0.5rem 1rem;
		border-radius: 999px;
		border: 1px solid var(--line);
		background: var(--card);
		font-weight: 600;
		font-size: 0.95rem;
	}

	.features {
		display: grid;
		grid-template-columns: repeat(auto-fit, minmax(16rem, 1fr));
		gap: 1rem;
	}

	article {
		background: var(--card);
		border: 1px solid var(--line);
		border-radius: 1rem;
		padding: 1rem 1.25rem;
	}

	h2 {
		font-size: 1.05rem;
		margin: 0 0 0.25rem;
	}

	article p {
		margin: 0;
		color: var(--muted);
	}
</style>
