# Cloud backup

Backup is off until you set it up, and it only uploads the notes you choose. Mohen has no built-in client ID yet, so you create a free one of your own. This takes a few minutes, once.

In Mohen, open **Sort and settings → Settings and backup… → Cloud backup** and choose one:

## Google Drive

1. In the [Google Cloud Console](https://console.cloud.google.com/), create a project and enable the **Google Drive API**.
2. Set up the OAuth consent screen and add your own account as a test user. While the project is in testing, Google ends the sign-in after 7 days. Publish it to avoid that.
3. Create an OAuth client ID of the type **TVs and Limited Input devices**.
4. Enter the client ID and client secret in Mohen.
5. Mohen shows a short code. Enter it at the address shown, on any phone or computer, and allow access.

Mohen can only see files it created itself.

## Dropbox

1. In the [Dropbox App Console](https://www.dropbox.com/developers/apps), create an app with **App folder** access and the permissions `files.metadata.read`, `files.content.read` and `files.content.write`.
2. Enter the app key in Mohen. A secret is not needed.
3. Sign in in the browser, then paste the code back into Mohen.

Dropbox has only been tested against a simulated server so far.

## Good to know

- Keep the secret to yourself and never post it in an issue.
- The `e-tablet` folder in the cloud holds PDFs, with the same folders as your shelf. Its `.inkdesk` folder holds the editable originals, which are needed to restore notes.
- Backup goes one way. Deleting a note on the tablet leaves the cloud file alone.
- Renaming or moving a note updates the same cloud file, so no second copy appears.
