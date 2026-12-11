# Couchbase Jetbrains Plugin

Welcome to the official Couchbase plugin for the Jetbrains Platform

The Couchbase JetBrains plugin provides support for Couchbase in JetBrains IDEs.

This means that you can use your favorite IDE to develop Couchbase applications, complete with code completion, syntax
highlighting, and debugging support.

# Installation

To install the plugin just search for Couchbase inside the plugins market place or go
to https://plugins.jetbrains.com/plugin/22131-couchbase

# Quick Tour

### Add Cluster Connection

To connect to a Couchbase Cluster, follow these steps:

1. Click on the "Add" icon.
2. Complete all the required fields with the necessary details.
3. Check "Use Secure Connection" if you are connecting to Capella or if your connection is using HTTPS.
4. Finally, click on the "Connect" button to establish a connection to the cluster.

<img src="doc/gifs/AddConnection.gif" height="80%" width="80%" alt="Add Connection to Cluster" />

For certificate authentication, select **Client certificate** under **Credentials →
Authentication**. Choose a PKCS#12 (`.p12`/`.pfx`) or Java (`.jks`) keystore containing
one client private key and its certificate chain, and enter its keystore password
(leave empty for a passwordless keystore). Add a PEM **Server CA** file when your
server uses a private certificate authority. TLS is enabled automatically; no
database username or password is requested. The server maps the certificate to a
Couchbase user and its roles. Keystore passwords use the IDE password safe; saved
connection settings contain file paths, not private keys or passwords.

This authenticates the explorer, document editor, SQL++ workbench, and REST-based
cluster views. The existing external import/export, migration, benchmark, and shell
launchers require a username/password connection; their actions explain this when
a certificate connection is active. Server-side client-certificate handling must
be enabled. See [Couchbase certificate authentication](https://docs.couchbase.com/java-sdk/current/howtos/sdk-authentication.html#authenticating-the-java-client-by-certificate).

To try it locally with Docker, run `python3 tools/start-certificate-test-cluster.py`.
This creates a separate local cluster and writes test certificates to the ignored
`build/certificate-demo/` directory. In **New Couchbase Connection**, use:

| Setting | Local test value |
| --- | --- |
| Connection string | `couchbases://localhost` |
| Authentication | Client certificate |
| Client keystore | Absolute path to `build/certificate-demo/client.p12` |
| Keystore password | `changeit` |
| Server CA | Absolute path to `build/certificate-demo/ca.pem` |

Click **Test Connection**, then **Save**. The bucket is `certificate_test`. The
cluster uses loopback ports 18091–18096 and 11207; its administrative console is
at `http://localhost:18080` (`Administrator` / `password`, local test credentials).
Existing test clusters are preserved. Test certificates expire after 30 days;
remove `build/certificate-demo/.fixture-version-2` and rerun the helper to regenerate
them. Stop this cluster with `docker stop couchbase-plugin-certificate`.

> **_NOTE:_** If you inform the "Default Bucket" field anc click on "Test Connection" we will run the SDK Doctor
> utility, which helps you to identify potential problems with your connection.

### Connect with OAuth 2.0 (JWT)

Select **OAuth 2.0 (JWT)** under **Credentials → Authentication**. Enter the
identity provider's HTTPS **Token endpoint**, **Client ID**, and **Client secret**
for an OAuth 2.0 client that can use the client credentials grant. The provider
must return a signed JWT access token for the Couchbase resource.

Expand **OAuth request options** if your provider requires scopes or a target.
Use **HTTP Basic** (`client_secret_basic`) or **Request body** (`client_secret_post`)
to match the provider's client configuration. Enter scopes as a space-separated
list. Set **Target parameter** to `audience` or `resource` if required.

The plugin enables TLS and verifies the Couchbase server certificate and
hostname. Use a host name covered by that certificate and select a PEM
**Server CA** if the cluster uses a private CA. The client secret is stored in
the IDE Password Safe. The plugin obtains an access token when connecting and
refreshes it on the live SDK connection and explorer REST requests. External
tools with password-only interfaces require a separate password connection.

For example, with Auth0, register an RS256 custom API and grant a machine-to-machine
application access to that API. Use `https://<tenant-domain>/oauth/token` as the
token endpoint. Select the client's configured authentication method, choose
`audience` as the target parameter, and enter the Auth0 API identifier as the
target value. The client secret comes from the machine-to-machine application.

On Couchbase Server 8.5, register the JWT issuer under `/settings/jwt` using the
token's exact issuer URL (including the trailing slash for Auth0), the API
audience, the `sub` claim, and the issuer's signing keys. For Auth0 the JWKS URI is
`https://<tenant-domain>/.well-known/jwks.json`. If Couchbase cannot verify the
JWKS endpoint's TLS certificate with its current trust configuration, add the
issuer's CA certificates in PEM format to `jwksUriTlsCa` and keep
`jwksUriTlsVerifyPeer` enabled. This trust configuration is for Couchbase's
connection to the identity provider. The plugin's **Server CA** instead trusts
the Couchbase cluster.

Enable `oauthBearerEnabled` on `/settings/security` for SDK authentication to
the Data service. Map the token subject to an external Couchbase user with the
roles needed for the explorer and the operations you use. An Auth0
machine-to-machine subject is typically `<client-id>@clients`. **Test Connection**
requests a token and then checks cluster connectivity and bucket discovery.

For the opt-in live Swing test, set `CB_JWT_HOST`, `CB_JWT_BUCKET`,
`CB_JWT_SERVER_CA`, `CB_JWT_TOKEN_ENDPOINT`, `CB_JWT_CLIENT_ID`,
`CB_JWT_AUDIENCE`, and `CB_JWT_SECRET_FILE` (the path to a private file containing
the client secret). This fixture uses `client_secret_post` and an `audience`
parameter. Run `./gradlew uiTest --tests '*JwtCouchbaseUiTest'` on a display or
under `xvfb-run`. Use a test bucket where the external user can read and write a
document and run SQL++ queries.

### Connect, Disconnect or Delete a Cluster Connection

Right-click on the connection to open the context menu. From the context menu, you will be able to choose between
options to Connect, Disconnect or Delete the Cluster.

<img src="doc/gifs/ConnectDisconnectCluster.gif" height="80%" width="80%" alt="Connect/Disconnect to Cluster" />

### Interact with Buckets and Scopes

Click on the bucket to see the list of Scopes associated with that bucket. Open the context menu on bucket to undertake
actions such as creating a new Scope, refreshing existing Scopes, or obtaining administrative information about the
Bucket.

<img src="doc/gifs/InteractWithBucketsScopes.gif" height="80%" width="80%" alt="Interact with Buckets and Scopes" />

### Interact with Collections and Indexes

Click on Scope to list Collections and Indexes. Open context menu on Collection directory to create a new Collection or
to refresh Collections.

<img src="doc/gifs/InteractWithCollectionIndexes.gif" height="80%" width="80%" alt="Interact with Collections and Indexes" />

Collections are listed alphabetically, ten at a time. Click **Load More** to show the
next ten. Right-click a collection and choose **Add to Favorites** or **Remove from
Favorites**. All favorites appear first when you open a scope, followed by its first
ten collections, with each collection shown only once.

Choose **Search Collection...** from the scope or Collections context menu to find
a collection without loading more pages. Collection names are fetched when you
first type, then filtered locally while you edit the search. Selecting a result
adds it to the current list. Collapsing the scope or Collections folder resets the
list to favorites plus the first ten; a search selection outside that first page
will only remain if you favorite it.

Select a scope, Collections folder, or collection and start typing to search
inside the tree with JetBrains' native speed search. It also searches collection
names outside the loaded pages, using one background snapshot per search session.
Use the arrow keys to navigate, **Enter** to keep a collection in the list, and
**Escape** to cancel the preview. Use the collection's right-click menu to add or
remove it from favorites. Favorited collections display a gray star; other
collections have no star. The Collections row shows the visible and total counts.

Dialogs that ask for a collection (Import, Export, Pillow Fight and Add
Relationship) follow the same rule: their collection list offers the scope's
favorites plus its first ten collections, loaded in the background, and a search
button next to the list opens the same search dialog to pick any other collection.
The ER diagram of a scope draws at most fifty collections, favorites first.

### Interact with Documents

1. Click on the desired Collection to list all the documents that have been stored within it.
2. To open a specific document, click on it to view its details and make any necessary changes.
3. If you need to create a new document or search for an existing one, you can open the context menu by right-clicking
   on the Collection directory.
4. Once you have made any necessary changes to a document, you can save it using the "Ctrl + S" or "Cmd + S" shortcut
   keys.

Document reads, creation, and saves run in the background. The editor remains
unsaved until the server accepts the captured version; edits made while a save is
pending remain unsaved. CAS conflict checks and expiration preservation still
apply. Project closing waits for pending saves and retains the project on failure.

<img src="doc/gifs/InteractWithDocuments.gif" height="80%" width="80%" alt="Interact with Documents" />

> **_NOTE:_** If the document has already changed in the server by the time you modify and save it, we will show a
> message alerting you of that and asking if you want to keep your version or the server's one.

### Plugin Log

The Couchbase JetBrains plugin offers a convenient logging feature that allows developers to easily log important
information, debug messages, and error reports directly from the plugin interface. This feature streamlines the
development process and helps developers track and analyze the plugin's behavior effectively.

<img src="doc/screenshots/Logging.png" height="80%" width="80%" alt="Logging" />

### Exporting the results of a SQL++ query

You can also export the results of a query to a file in either CSV or JSON format. This functionality simplifies data
analysis and sharing, allowing developers to easily save query results for further processing or to share data with
other team members.

<img src="doc/screenshots/QueryExport.png" height="80%" width="80%" alt="Exporting the results of a N1QL query" />

### Autocomplete for SQL++ queries

With autocomplete, the Couchbase JetBrains plugin provides suggestions for SQL++ keywords and functions as developers
write queries. This intelligent feature enhances coding efficiency by offering relevant options for completing SQL++
statements, helping users write accurate and syntactically correct queries while working with Couchbase databases.

<img src="doc/screenshots/Autocomplete.png" height="80%" width="80%" alt="Autocomplete for N1QL queries" />

### View Document Metadata

Right-click on a document and access its metadata. The metadata is read-only, and any changes to it won't be persisted.
This functionality provides developers with a convenient way to inspect and modify document metadata during the
development process without impacting the actual data stored in the Couchbase database.

<img src="doc/screenshots/DocumentMetadata.png" height="80%" width="80%" alt="View Document Metadata" />

### Connection Color

You can set custom colors for each Connection. This functionality proves beneficial when distinguishing between
different environments, such as Production and Development, to prevent accidental changes to critical data. Users can
easily pick colors using a color picker, and the chosen color is then displayed as a small line in the tree or
workbench, providing a visual indicator of the active connection. If you switch to connect to another cluster that
doesn't have a color set, the interface reverts to its default appearance. This feature streamlines development
workflows and helps users maintain clarity and organization within the Couchbase plugin.

<!-- 3 images -->
<img src="doc/screenshots/ConnectionColor1.png" height="80%" width="80%" alt="Connection Color" />

<img src="doc/screenshots/ConnectionColor2.png" height="80%" width="80%" alt="Connection Color" />

<img src="doc/screenshots/ConnectionColor3.png" height="80%" width="80%" alt="Connection Color" />

### Cluster Connection Statistics

By right-clicking on an active connection, developers can easily access and analyze statistics from the bucket and
cluster, providing valuable insights into the performance and health of their Couchbase databases. This feature empowers
users to make informed decisions and optimize their database configurations for better overall efficiency and
reliability.

<!-- 4 images: 1 top, 3 side by side -->

<img src="doc/screenshots/ClusterConnectionOverview.png" height="80%" width="80%" alt="Cluster Connection Statistics" />

<img src="doc/screenshots/ClusterConnectionStatistics1.png" height="80%" width="80%" alt="Cluster Connection Statistics" />

<img src="doc/screenshots/ClusterConnectionStatistics2.png" height="80%" width="80%" alt="Cluster Connection Statistics" />

<img src="doc/screenshots/ClusterConnectionStatistics3.png" height="80%" width="80%" alt="Cluster Connection Statistics" />

### View Index Statistics

The latest enhancement in the Couchbase JetBrains plugin enables users to access statistics for each index effortlessly.
By simply right-clicking on a specific index and selecting "View Stats," developers can gain valuable insights into the
index's performance and usage. This feature streamlines the monitoring and optimization of indexes, helping users
fine-tune their Couchbase database for improved query performance and overall efficiency.

<img src="doc/screenshots/IndexStatistics1.png" height="80%" width="80%" alt="View Index Statistics" />
<img src="doc/screenshots/IndexStatistics2.png" height="80%" width="80%" alt="View Index Statistics" />

### Selective Query Execution

With the updated Couchbase JetBrains plugin, users gain the ability to select a specific query for execution when
dealing with multiple queries. This functionality proves invaluable when working with complex tasks involving multiple
queries, allowing developers to choose and run a particular query with ease. This feature enhances productivity and
simplifies the query execution process, ensuring that developers can focus on the specific task at hand without any
unnecessary steps or confusion.

<img src="doc/screenshots/SelectiveQueryExecution.png" height="80%" width="80%" alt="Selective Query Execution" />

### Query history and workbench actions

Use the history arrows to browse previous queries. Moving forward past the newest
query restores your current draft, including edits made before browsing. Edits to
recalled queries are also kept while navigating. Empty history disables both
arrows and shows **No history**.

**Execute**, **Explain**, and **Format Code** remain on the workbench toolbar.
**More Query Actions** contains **Advise**, **Saved Queries**, **Named Parameters**,
**Favorite Query**, and **Query Options**.

Tree requests show what is loading. A failed request offers a **Retry** row,
activated by clicking it or pressing Enter. Retrying a failed page keeps the
items already loaded. Empty nodes distinguish **No collections**, **No documents**,
and **No matching documents** when a document filter excludes all results.
Collections confirmed to contain no documents hide **Schema**. Refreshing after
adding a document restores it; an empty filtered page does not hide it on a populated collection.

### Read-Only Mode

Read-only protection checks every statement before starting a multi-statement
script. Individual queries and transactional script statements also use the
server's read-only query option.

If you are accessing sensible environments and are afraid of changing any data by mistake, the plugin also offers a
read-only mode. Once activated, an eye icon appears next to the connection's name, indicating that the plugin is in
read-only mode. In this mode, any actions that might modify the server, such as creating documents, adding scopes,
collections, indexes, importing data, etc., are hidden to prevent accidental changes to the database.

Furthermore, the plugin performs validation checks, and if a user attempts to run a query with mutation operations while
in read-only mode, a notification is triggered to alert the user about the read-only status. This read-only mode
provides an additional layer of security and peace of mind for developers, ensuring that sensitive data and critical
configurations remain protected from accidental alterations while using the plugin.

<!-- 4 images -->
<img src="doc/screenshots/ReadOnlyMode1.png" height="80%" width="80%" alt="Read-Only Mode" />
<img src="doc/screenshots/ReadOnlyMode2.png" height="80%" width="80%" alt="Read-Only Mode" />
<img src="doc/screenshots/ReadOnlyMode3.png" height="80%" width="80%" alt="Read-Only Mode" />
<img src="doc/screenshots/ReadOnlyMode4.png" height="80%" width="80%" alt="Read-Only Mode" />

## Testing

Run the existing tests with `./gradlew test`. The separate `./gradlew uiTest` suite
drives real plugin dialogs with mouse and keyboard input and uses a temporary
Couchbase Docker container for document workflows. See [UI tests](doc/ui-tests.md)
for prerequisites, Linux/Xvfb commands, coverage, and test reports.

## License

MIT. See individual files for details.


---

## 📢 Support Policy

We truly appreciate your interest in this project!  
This project is **community-maintained**, which means it's **not officially supported** by our support team.

If you need help, have found a bug, or want to contribute improvements, the best place to do that is right here — by [opening a GitHub issue](https://github.com/Couchbase-Ecosystem/couchbase_jetbrains_plugin/issues).  
Our support portal is unable to assist with requests related to this project, so we kindly ask that all inquiries stay within GitHub.

Your collaboration helps us all move forward together — thank you!
