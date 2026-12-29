# Related MapTool headless projects

## Legacy StandaloneServer

Chris Niemira's launcher bootstraps MapTool's native `MapToolServer` with a
small Java entry point. Its README describes pairing the launcher with an
extracted MapTool 1.3 distribution and identifies 1.3b91 as the tested
version. The documented hosting workflow loads a saved `.cmpgn` and uses a
client to save campaign changes. [Original README](https://github.com/cniemira/maptool-StandaloneServer)
and [server source](https://github.com/cniemira/maptool-StandaloneServer/blob/master/src/net/rptools/maptool/server/StandaloneServer.java)

GitHub identifies both Antafes and smaudet as forks of Niemira's repository.
They share the same server-bootstrap lineage. Antafes documents a change to
the default MapTool JAR name. The smaudet fork adds an Ant/Ivy build and
documents JVM properties for server configuration. All three READMEs retain
the 1.3b91 test baseline and the saved-campaign hosting workflow.
[Antafes repository](https://github.com/Antafes/maptool-StandaloneServer),
[smaudet repository](https://github.com/smaudet/maptool-StandaloneServer),
[Antafes fork metadata](https://api.github.com/repos/Antafes/maptool-StandaloneServer),
and [smaudet fork metadata](https://api.github.com/repos/smaudet/maptool-StandaloneServer)

## Mote

The Mote Project's 2014 beta notes describe a command-line `-headless` mode,
`-campaign` for selecting a campaign, and `-server` for startup using saved
server preferences. The June notes distinguish headless hosting from the
GUI quickstart option. The January 2015 RC5 notes say headless server work
was suspended while the team focused on stabilizing the application.
[Project blog](https://mote-project.weebly.com/),
[April 2014 notes](https://mote-project.weebly.com/blog/archives/04-2014),
[June 2014 notes](https://mote-project.weebly.com/blog/archives/06-2014),
and [January 2015 notes](https://mote-project.weebly.com/blog/archives/01-2015)

## RPTools Xpra guide

Akaiku's guide on the RPTools development wiki uses Xpra to run the normal
MapTool desktop application on a virtual display. A remote operator can
attach to the GUI and detach while MapTool remains running. The workflow
retains the graphical application lifecycle and documents MapTool 1.5.13.
[RPTools wiki guide](https://github.com/RPTools/maptool/wiki/Running-MapTool-Headless)
and [readable mirror](https://github-wiki-see.page/m/rptools/maptool/wiki/Running-MapTool-Headless)

## Architectural comparison

| Project | Runtime and startup | Intended use |
| --- | --- | --- |
| Legacy StandaloneServer family | MapTool 1.3b91 server bootstrap with a saved campaign | Host a native multiplayer server |
| Mote beta | Mote command-line headless hosting and campaign selection | Run a lightweight game host |
| RPTools Xpra guide | Desktop MapTool 1.5.13 on a virtual display | Remotely operate a persistent graphical host |
| Headless MapTool | Pinned MapTool 1.18.9 official standalone JAR with a Headless production JAR, connected and offline modes, native default campaign creation, isolated JVM sessions | JSON-lines IPC for AI consumers and automated framework regression |

Headless has demonstrated connected read-only operation and installed offline
startup. Native library preparation, inspection, explicit activation and
teardown are implemented, with activation and teardown validated in guarded
development runs. Installed dev.3 activation qualification is pending.
Deterministic native macro execution for end-to-end framework regression
remains an objective. Framework scenarios and assertions are consumer-owned.
[Architecture](ARCHITECTURE.md), [protocol](PROTOCOL.md), and
[production validation](PRODUCTION-VALIDATION.md)

## Licensing and provenance

GitHub exposes no repository-level license for the three StandaloneServer
repositories. The inspected trees contained no standalone license or copying
file, and the launcher sources did not carry a license header. Any proposed
reuse would need to establish terms for the launcher and independently
verify the provenance and terms of bundled material.
[Original repository metadata](https://api.github.com/repos/cniemira/maptool-StandaloneServer),
[Antafes metadata](https://api.github.com/repos/Antafes/maptool-StandaloneServer),
and [smaudet metadata](https://api.github.com/repos/smaudet/maptool-StandaloneServer)

The Mote posts establish feature history. A license covering the historical
headless implementation was not verified. The Xpra page is credited to
Akaiku as a deployment reference. These projects are historical references
and supply no Headless runtime dependencies. Headless records the provenance
and licensing of its pinned MapTool material separately.
[MapTool 1.18.9 provenance](../third_party/maptool/1.18.9/provenance.md)
