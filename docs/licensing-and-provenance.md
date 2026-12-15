# Licensing and Provenance Review

> This review and its [inventory](provenance-inventory.csv) record the v0.0.1 release decision.
> The Android app now lives in [apps/android](../apps/android/). The Gemini/OpenClaw
> experiment was subsequently retired and remains in [Git history](https://github.com/ego-flow/ego-flow-app/tree/7816f2613063483cc54d6a590def10ea35fad4a8/samples/CameraAccess).
> The [current iOS app](../apps/ios/) is a separate project. See the
> [current notices](../THIRD_PARTY_NOTICES.md) for its origins and dependencies.

## Status

**Open — mixed-scope release risk accepted.** This document records provenance evidence; it does not grant a license or replace legal review. The unresolved rights block an MIT/OSI claim for the app repository, but the approved `v0.0.1` plan may retain the source only if it is clearly presented as source-available under the applicable upstream terms and excluded from EgoFlow's MIT claim.

Do not describe this repository as entirely MIT-licensed until the open questions below are resolved. The root `LICENSE` currently contains Meta Wearables Developer Terms rather than an OSI-approved license for EgoFlow's first-party code.

## Approved v0.0.1 release decision

- Use `ego-flow-app/main` as the app release candidate.
- Preserve `origin/extentos` exactly as-is; do not merge, modify, delete, or force-push that branch.
- Publish `ego-flow-server` and `ego-flow-py` as the MIT open-source components.
- Present `ego-flow-app` as a mixed, source-available component governed by the applicable Meta and other upstream terms.
- Exclude the app repository, Meta SDK, recorded sample code, and provenance-uncertain derivatives from every EgoFlow MIT or OSI-open-source claim.
- Preserve upstream notices and state that written redistribution permission remains unresolved.
- Keep the long-term independently authored MIT client as a follow-up objective rather than claiming it has already been achieved in `v0.0.1`.
- Retain the iOS Experimental directory as source reference only; exclude it from supported builds and the contest demonstration, and state that submitted Core artifacts do not call a runtime AI model.

## Intended outcome

- License EgoFlow-owned app code under MIT, consistently with `ego-flow-server` and `ego-flow-py`.
- Treat Meta Wearables SDK packages as proprietary external dependencies, not as EgoFlow or OSI-licensed code.
- Preserve all upstream copyright and notice obligations.
- Publish the whole `ego-flow-app` repository as OSI open source only after copied or adapted source has a compatible redistribution basis or has been independently replaced.

## Release boundary

| Profile | Scope | Support status |
| --- | --- | --- |
| EgoFlow Core | Android app, transport modules, EgoFlow server integration | Official release and contest scope |
| EgoFlow Experimental AI Reference | iOS sample, Gemini Live, OpenClaw bridge | Unsupported experimental reference |

The profile distinction limits product support and SBOM claims. It does not remove copyright or license obligations for source retained in this repository.

## Recorded upstreams

| Component | Recorded source | Recorded revision | License evidence at that revision | Current disposition |
| --- | --- | --- | --- | --- |
| Meta Wearables DAT Android sample | `https://github.com/facebook/meta-wearables-dat-android` | `82af01b2b9bf9f76b596be671f9b883f568e5286` | Root `LICENSE` points to Meta Wearables Developer Terms and Acceptable Use Policy | Not eligible for MIT relicensing under reviewed terms; replace derived source |
| Meta Wearables DAT iOS sample | `https://github.com/facebook/meta-wearables-dat-ios` | `28a81e14735c563bbf1504a76189b766c2a04c4e` | Root `LICENSE` points to Meta Wearables Developer Terms and Acceptable Use Policy | Not eligible for MIT relicensing under reviewed terms; move to restricted repository |
| VisionClaw | `https://github.com/Intent-Lab/VisionClaw` | `917a05f79c4cbf8afff711b22f1057ff262eb6fa` | Root `LICENSE` points to the same Meta terms; it is not an OSI license grant | No OSI grant found; move related source to restricted repository |

The applicable terms are available at:

- `https://wearables.developer.meta.com/terms`
- `https://wearables.developer.meta.com/acceptable-use-policy`

The terms page requires an authenticated Meta session. The review recorded below used the
Wearables Developer Terms last updated October 6, 2025, retrieved on August 18, 2026 through the
EgoFlow Managed Meta developer account. Credentials and session material are intentionally not
recorded in this repository.

## Authenticated terms review

This is an engineering release decision, not legal advice. Section references below are to the
[Meta Wearables Developer Terms](https://wearables.developer.meta.com/terms) reviewed in the
account context recorded above.

- Section 2(a) grants only a limited, non-transferable, non-sublicensable, non-assignable, and
  revocable license to use the Technology for an Integration with Meta-approved products.
- Section 2(b)(i) permits modifying or using sample apps or sample source only when the
  documentation accompanying the Technology expressly authorizes it. This exception does not
  grant MIT relicensing rights.
- Section 2(b)(ix) prohibits removing or changing license terms, policy links, copyright notices,
  and related notices.
- Section 2(b)(x) prohibits using or redistributing the Technology in a way that would subject it,
  any portion of it, or Meta to an open-source license or other restrictions.
- Section 10(a) states that Meta or its licensors own the Technology, including sample apps,
  sample code, and all derivatives. EgoFlow retains rights only in its Integration excluding the
  Technology.
- Section 10(b) recognizes separately licensed third-party material, but no separate OSI license
  grant was found for the recorded Meta sample files.
- Section 13(a) allows Meta to terminate the license at its discretion. Section 13(c) then requires
  stopping use of the Technology and Integrations incorporating it and destroying or returning
  copies of the Technology and confidential information.

### Engineering conclusion

The reviewed terms do not provide a basis to redistribute the recorded Meta sample or derivative
source under MIT or another OSI-approved license. Public availability on GitHub and permission to
modify an authorized sample for an Integration are not permission to sublicense that source.

An MIT-licensed EgoFlow client may integrate with the separately supplied proprietary DAT SDK only
if the client contains independently authored EgoFlow code, keeps the SDK and Meta Technology out
of the MIT grant, preserves required notices, complies with the applicable documentation, and
passes Meta's Integration Review before general release. Written Meta permission would be required
to change this conclusion for copied or derivative sample source.

## Initial source-scope evidence

The repository's existing `THIRD_PARTY_NOTICES.md` declares both mobile samples to be adapted from the upstreams above. Local inspection found Meta copyright headers in 24 iOS files and 18 Android files.

### Android Core

Meta-header files cover approximately 3,676 lines and include the following high-impact areas:

- application and Gradle setup
- `MainActivity`
- `StreamViewModel` and `StreamUiState`
- wearable state and view models
- streaming and non-streaming Compose screens
- shared UI components and resources

Several additional Android files share names and structure with the recorded VisionClaw tree. A shared name is only a triage signal, not proof of copied expression. Each file still requires line-level or history-based review.

### iOS Experimental AI Reference

Every current Swift source basename was found in at least one of the recorded Meta iOS or VisionClaw trees. Gemini, OpenClaw, settings, audio, and phone-camera files align with the recorded VisionClaw scope; DAT views and view models align with both upstream trees.

Until rights are confirmed, treat the entire `samples/CameraAccess` source tree as derived or provenance-uncertain rather than EgoFlow-only MIT code.

### Assets and notices

Review icons, launcher images, test images, test videos, and the copied `NOTICE` independently from source code. Asset copyright and redistribution rights do not follow automatically from a source-code license.

## File-level v0.0.1 inventory

The machine-readable [provenance inventory](./provenance-inventory.csv) covers the 248 non-ignored files in the v0.0.1 release-candidate worktree. It compares Git blobs and relevant paths against the three recorded upstream revisions. The generator and exact upstream checkouts are recorded outside the app release tree so the audit can be reproduced without adding temporary source copies to the repository.

| Area | Candidate EgoFlow-authored | Exact upstream copy | Modified upstream or provenance-uncertain | Total |
| --- | ---: | ---: | ---: | ---: |
| Android release | 112 | 17 | 26 | 155 |
| iOS Experimental | 0 | 33 | 30 | 63 |
| Project documentation | 18 | 0 | 0 | 18 |
| Project policy | 0 | 2 | 0 | 2 |
| Repository metadata | 10 | 0 | 0 | 10 |
| **Total** | **140** | **52** | **56** | **248** |

The upstream exact-copy counts overlap because the same blob can appear in more than one recorded source: 21 inventoried files match the Meta Android revision, 25 match Meta iOS, and 51 match VisionClaw. Forty-two files under the two sample trees contain a Meta copyright marker; the copied root `NOTICE` adds one more repository-wide marker.

`candidate-egoflow-authored` is an engineering triage label, not proof of ownership. The public `main` history is a single snapshot, so those files have no earlier Git authorship trail. A file enters that class only when it is not an exact upstream blob, has no Meta marker, and has no relevant same-path match in the recorded upstream trees. All app files remain outside the app-wide OSI claim under the approved mixed-scope decision.

The inventory assigns a release disposition to every path:

- exact or modified upstream Android material: retain only under the mixed source-available scope, preserve notices, and keep written permission pending;
- iOS Experimental: retain as reference source only, never include in the MIT claim, and exclude it from supported builds and the contest demonstration;
- EgoFlow `CONTRIBUTING.md` and `CODE_OF_CONDUCT.md`: replaced the copied Meta policy/contact text and now enforce the approved mixed-scope contribution gate;
- root `LICENSE`: retain the Meta terms pointer and add a clear mixed-scope explanation rather than replacing it with MIT;
- root `NOTICE` and `THIRD_PARTY_NOTICES.md`: preserve and reconcile with the final source and binary artifacts;
- candidate EgoFlow-authored app files: retain as source-available in `v0.0.1`, without treating the classification as an app-wide OSI grant.

## Signed Android APK binary reconciliation

The signed v0.0.1 APK with SHA-256 `4f48f8f07d0b77210ed48b150e04c66864d653885b3a12cd184c9e16d75a850b` contains 308 native `.so` entries: 77 library names for each of `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`. The reproducible [native-binary inventory](./android-native-binary-inventory.csv) matches every APK entry to one of seven resolved AAR coordinates by ABI-relative path and exact binary SHA-256. Its generator is [`tools/generate-android-binary-inventory.sh`](https://github.com/ego-flow/ego-flow-app/blob/v0.0.1/tools/generate-android-binary-inventory.sh), and the committed CSV SHA-256 is `bc5f7666d870de80f379c487fad3e6eb6d35084659375f5e7678367b34a5daf3`.

The result closes the package-attribution gap for the current signed APK: every packaged native entry has an exact supplying AAR. It does not prove that each native subcomponent has a separate redistribution grant. Package-level license evidence and the Meta Android `NOTICE` remain authoritative, and Meta `mwdat-core`/`mwdat-camera` stay outside the EgoFlow MIT/OSI claim.

## Rights questions to answer

Record an explicit answer and supporting evidence for every row.

| Question | Required evidence | Status |
| --- | --- | --- |
| May the recorded sample source be redistributed publicly? | Sections 2(a), 2(b), and 10(a), or written Meta confirmation | Not established; source release blocked |
| May the sample source be modified and redistributed? | Section 2(b)(i) and accompanying documentation | Modification is conditional; OSI redistribution is not granted |
| May derivative files be relicensed under MIT? | Sections 2(a), 2(b)(x), and 10(a) | No basis in reviewed terms; written Meta grant required |
| May an MIT client depend on the proprietary DAT SDK? | Sections 2(a), 2(d), 4(a), and 10(a) | Conditionally, as a separate proprietary dependency after compliance and Integration Review |
| Which notices must accompany source, APK/AAB, and iOS builds? | Section 2(b)(ix), upstream `NOTICE`, and artifact review | Signed Android APK reconciled to seven AAR coordinates and publisher notices; existing notices and Meta terms remain, while any future AAB/iOS artifact requires its own review |
| Are Meta names, logos, and sample assets permitted in EgoFlow branding? | Section 10(d) and asset-specific permissions | Origin attribution only; no endorsement implication; assets require separate permission |
| Does VisionClaw add any separate contributor or research-code rights? | VisionClaw authors' written permission or an independent license grant | Open |

## Operational obligations surfaced by the review

These items will be handled in the privacy, security, and release-readiness phases. They do not
change the source-licensing conclusion above.

- Section 4 requires Meta Integration Review before an Integration is generally released and
  permits ongoing compliance monitoring.
- Section 5 limits Technology Data use to operating, supporting, maintaining, or improving the
  user-requested Integration and complying with law. It restricts sharing, requires proof of user
  direction or consent where applicable, imposes written obligations on service providers, and
  requires deletion in specified circumstances.
- Section 6 requires an accurate privacy policy covering data, processing, purposes, and deletion
  requests.
- Section 7 requires appropriate safeguards, a public vulnerability-reporting channel, prompt
  remediation, and notification to Meta of relevant security incidents.
- Any external AI processor receiving Technology Data must be assessed as a service provider under
  Section 5 before release; disclosure in an AI appendix or SBOM alone does not satisfy the data-use
  obligations.

## Long-term strict-OSI fallback

1. Preserve the recorded upstream revisions and applicable terms.
2. Treat the reviewed terms as insufficient for sample-source redistribution or MIT relicensing
   unless Meta supplies a separate written grant.
3. Classify each shipped file as `first-party`, `derived`, `external dependency`, or `asset`.
4. Apply MIT only where EgoFlow owns the relevant rights.
5. Independently reimplement the minimum Android Core flow from public SDK documentation and
   EgoFlow requirements.
6. Move the iOS Experimental AI Reference to a separate restricted lab repository.
7. Retain provenance records without copying restricted source into the MIT repository.

The minimum Android Core flow is registration, wearable or phone-camera acquisition, stream start, stream stop, and failure recovery. Reimplementation should use a new state model and UI rather than reproduce upstream file structure.

The approved `v0.0.1` mixed-scope release does not execute this fallback yet. It remains the path to a future app repository that can be presented as MIT/OSI open source without relying on unresolved sample-source rights.

## Not authorized yet

- Replacing the root `LICENSE` with MIT for the entire existing tree
- Removing upstream copyright headers
- Calling Meta SDK or the recorded sample code open source
- Shipping a release that claims complete OSI licensing
- Treating public GitHub access as permission to relicense

## Review record

| Date | Reviewer | Evidence reviewed | Result |
| --- | --- | --- | --- |
| 2026-08-18 | Initial repository audit | Recorded upstream revisions, root license files, local headers, `THIRD_PARTY_NOTICES.md` | Rights unresolved; strategy and fallback documented |
| 2026-08-18 | Authenticated terms review | Meta Wearables Developer Terms, last updated 2025-10-06; Sections 2, 4-7, 10, 12-13 | Meta-derived source is not eligible for MIT/OSI relicensing under reviewed terms; clean-room Android replacement and iOS separation required |
| 2026-08-21 | v0.0.1 scope decision | User-approved mixed release, `main` candidate, `extentos` preservation constraint | App remains outside EgoFlow MIT/OSI claim; server and Python are the open-source components |
| 2026-08-21 | File-level worktree inventory | 242 paths compared by blob, relevant path, header, and recorded upstream revision | 52 exact upstream copies, 56 modified/uncertain, 134 candidate EgoFlow-authored; every path had a release disposition |
| 2026-08-26 | File-level release-candidate inventory refresh | 248 paths compared by blob, relevant path, header, and recorded upstream revision | 52 exact upstream copies, 56 modified/uncertain, 140 candidate EgoFlow-authored; every current path has a release disposition |
| 2026-08-21 | iOS and AI scope decision | Public source retention versus supported product and contest demo | iOS Gemini/OpenClaw source remains reference-only; excluded from builds/demo; submitted Core has no runtime model |
| 2026-08-21 | Signed Android APK native scan | 308 APK `.so` entries compared with seven resolved AARs by path and SHA-256 | 308 exact, unambiguous matches across four ABIs; publisher licenses/notices recorded without inferring relicensing |
| 2026-08-22 | Authenticated Meta distribution inspection | EgoFlow project configuration, versions, release channel, and Required actions | Meta 0.0.1 is Ready on `egoflow_release`; its Android signature matches the signed v0.0.1 APK; Extentos 0.0.3/live configuration unchanged; no outstanding actions, without inferring written redistribution permission or general-release approval |
