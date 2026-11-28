# Pack bundles

A bundle is one JSON download containing the resources needed for a typing style. It is an envelope, not a fifth resource kind: `{ "bundle_version": 1, "resources": [...] }`. The entries are existing single-resource objects. Include the layout and any transliteration scheme or dictionary named by the input method. Legacy single-resource imports still work.

On Android, go to **Configure → Language resources → Import from file**. Importing the same content again does not change the installation. Replacing different content under an installed stable ID requires confirmation. Android limits imports to 32 MiB per file and stages at most 40 MiB of uncompressed resource JSON and 128 resources across bundled and imported packs; those are staging limits, not peak memory limits.

In the web app, open **Pack Editor** to create and download a bundle. To revise an editor export, use **Open bundle** and **Bump version** before exporting the update. Reopening preserves the input method and dictionary IDs.

## Identity and compatibility

Layouts and transliteration rules are immutable inside bundles. Their IDs are `sha256.` followed by 64 lowercase hexadecimal digits: the SHA-256 of the RFC 8785 canonical JSON for the resource object, omitting only the nested `resource.id` field. A change to the content gets a different ID. An input method references its layout and, when applicable, its transliteration rules by those IDs. A dictionary and an input method retain stable IDs, so a replaced edition can keep its place in installed typing settings. A content hash can identify the exact dictionary edition without making it the family ID.

Identity checks and compatibility checks answer different questions. A hash can confirm that the content is exactly what the method references. It does not demonstrate that the layout emits the right keys, that a scheme feels natural to type, or that a file came from a particular publisher. The input method is the place to pair resources: a scheme does not name or require a particular layout. Test phonetic examples in the editor and on the intended keyboard, including any punctuation used as part of a word.

## Personal words and storage

A published dictionary is a read-only base word list. Personal words belong to the user, not the downloaded edition: keep them separate so replacing a base dictionary does not replace them. Match personal words by language and output script, so Assamese typed in Latin letters does not pick up Assamese-script entries.

JSON remains the interchange format. An implementation can build a local lookup index without changing the export format. A binary cache is only worth adding when measurements justify it, and should always be rebuildable from the source data.
