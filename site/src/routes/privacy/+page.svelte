<svelte:head>
	<title>Privacy policy · Estuary</title>
	<meta name="description" content="Estuary collects nothing. What happens to your data when you use it." />
</svelte:head>

<article>
	<h1>Privacy policy</h1>
	<p class="date">Effective 7 December 2026</p>

	<p>
		Estuary is an Android app for Matrix and WhatsApp. In short: <strong>we collect nothing.</strong>
		Estuary has no analytics, ads or trackers, and sends nothing to us. No server of ours handles
		your messages or account details.
	</p>

	<h2>Where your data goes</h2>
	<ul>
		<li>
			Your messages, media and account details travel only between your phone and the services you
			sign in to: your Matrix homeservers and WhatsApp. Their own privacy policies cover what they
			receive.
		</li>
		<li>
			Calls go through those services too: the call server your Matrix homeserver names, and
			WhatsApp's relays.
		</li>
		<li>
			When you send a WhatsApp message with a link, your phone loads that page to attach a preview.
			You can turn this off in Settings › Preferences. Matrix link previews come from your
			homeserver.
		</li>
		<li>
			Google Play may collect information about installs and crashes under
			<a href="https://policies.google.com/privacy">Google's privacy policy</a>.
		</li>
	</ul>

	<h2>On your phone</h2>
	<p>
		Messages, encryption keys and settings are stored only on your phone and are left out of Android
		backups. Signing out of an account or uninstalling Estuary removes them from the phone.
	</p>

	<h2>Permissions</h2>
	<p>Estuary asks for a permission only when a feature needs it:</p>
	<ul>
		<li>Contacts: to show names from your phone's contacts. They stay on your phone.</li>
		<li>Microphone and camera: for calls, voice notes, photos and videos.</li>
		<li>Location: only when you share your location in a chat.</li>
		<li>Notifications: for new messages and calls.</li>
	</ul>

	<h2>Children</h2>
	<p>Estuary is not meant for children under 13.</p>

	<h2>Changes and contact</h2>
	<p>
		If this policy changes, the new version will be posted here with a new date. Questions:
		<a href="mailto:contact@sanyamseac.rf.gd">contact@sanyamseac.rf.gd</a>.
	</p>
</article>

<style>
	article {
		padding: 2rem 0 1rem;
	}

	h1 {
		margin: 0;
		font-size: 2rem;
	}

	.date {
		color: var(--muted);
		margin-top: 0.25rem;
	}

	h2 {
		font-size: 1.15rem;
		margin: 1.75rem 0 0.5rem;
	}

	ul {
		padding-left: 1.25rem;
	}

	li + li {
		margin-top: 0.5rem;
	}
</style>
