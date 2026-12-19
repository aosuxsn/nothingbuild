# Close the Store from your Render server

`server.js` has a public route, `GET /api/store-status`, that answers `{ "closed": true|false, "message": "..." }`
from two environment variables. Nothing else is needed on the server (no database, no new files).

1. Put the new `server.js` in your server repo (replace the old file) and let Render deploy it.
2. To CLOSE the Store: Render -> your service -> **Environment** -> add

   | Key | Value |
   |---|---|
   | `STORE_CLOSED` | `on` |
   | `STORE_CLOSED_MESSAGE` | optional, for example `Back soon` |

   Save. Render restarts the service (about a minute).
3. To OPEN it again: set `STORE_CLOSED` to `off`, or delete it. Save.

While it is closed, the Store tab shows a dialog (a small shop with its shutters down and a swinging CLOSED sign) saying "The Store is closed right now" with your message (or "Please check back in a little while."). It sits over the Store tab only and cannot be closed; the bottom tabs and the rest of the app keep working. Behind it the tab shows the same message with a "Check again" button.

The app asks every time the Store tab is opened and when "Check again" is tapped. If the server is asleep, restarting
or an old version without this route, the Store simply works as normal.

While the Store is closed, the blue Publish button is hidden and "Publish an app" / "Your apps" in the avatar menu do nothing. They work again as soon as the Store opens.
