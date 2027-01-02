# Changelog

## [2.1.2](https://github.com/Jevzo/ogcloud/compare/v2.1.1...v2.1.2) (2027-01-02)


### Bug Fixes

* **chart:** keep many uploads at once from killing the web pods ([faed42f](https://github.com/Jevzo/ogcloud/commit/faed42ff2b77883f3fbf536eb459c2ec1ed4f9b0))
* **deploy:** keep many uploads at once from killing Traefik ([faed42f](https://github.com/Jevzo/ogcloud/commit/faed42ff2b77883f3fbf536eb459c2ec1ed4f9b0))

## [2.1.1](https://github.com/Jevzo/ogcloud/compare/v2.1.0...v2.1.1) (2026-12-31)


### Performance Improvements

* less CPU while nobody plays, and a bot for our Discord ([#190](https://github.com/Jevzo/ogcloud/issues/190)) ([2947d68](https://github.com/Jevzo/ogcloud/commit/2947d682826c33e8a3270a721b72b128b2aa2c88))

## [2.1.0](https://github.com/Jevzo/ogcloud/compare/v2.0.0...v2.1.0) (2026-12-30)


### Features

* every table scrolls in its own box and loads by itself ([#189](https://github.com/Jevzo/ogcloud/issues/189)) ([5c25459](https://github.com/Jevzo/ogcloud/commit/5c25459cb3f7dc3f468dd8ee75dbc5c7f6f5e0f5))
* the dashboard gone through page by page ([#187](https://github.com/Jevzo/ogcloud/issues/187)) ([4ec4368](https://github.com/Jevzo/ogcloud/commit/4ec4368fb4248ca5b709b5d8e6e172459f2ebaa5))
* **web:** a row's actions stand in its menu, drawers go ([fa8bdea](https://github.com/Jevzo/ogcloud/commit/fa8bdea8dd7403a383e7dc78edb29a20a443ef7b))
* **web:** lists are edited as one box per value ([32f05ab](https://github.com/Jevzo/ogcloud/commit/32f05abd1e938e60776a78ade28d222f04a0360e))


### Bug Fixes

* **ui:** the open tab's line lies flat on the divider ([5704616](https://github.com/Jevzo/ogcloud/commit/5704616e1d08eddce42ea6b03aae37f11d5fb0a2))
* **web:** the page no longer jumps when a menu closes ([f085771](https://github.com/Jevzo/ogcloud/commit/f085771f897156d4711bf63815b6403c844192a7))


### Performance Improvements

* **chart:** health checks that start a program are rare ([96afaf4](https://github.com/Jevzo/ogcloud/commit/96afaf46f72292613520f6b3662175eed270d371))

## [2.0.0](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.18...v2.0.0) (2026-12-29)


### Features

* OgCloud 2.0 ([#176](https://github.com/Jevzo/ogcloud/issues/176)) ([7ce1b32](https://github.com/Jevzo/ogcloud/commit/7ce1b32e21a3dfe5a161fd1169af48d256faa89e))
* the web entry in a namespace of its own ([#175](https://github.com/Jevzo/ogcloud/issues/175)) ([eb6abdc](https://github.com/Jevzo/ogcloud/commit/eb6abdca47710c956584974126083fe0828cef08))

## [2.0.0-alpha.18](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.17...v2.0.0-alpha.18) (2026-12-29)


### Features

* a chat filter that may punish ([#172](https://github.com/Jevzo/ogcloud/issues/172)) ([1be95a8](https://github.com/Jevzo/ogcloud/commit/1be95a8850ae33d0f9dd131ae39a8dda4fee4db1))
* **landing:** show how a report becomes a case ([baa98b1](https://github.com/Jevzo/ogcloud/commit/baa98b1c70645b66b9d21bd65b5bc714f5bce223))
* moderators join reported players without being seen ([#168](https://github.com/Jevzo/ogcloud/issues/168)) ([10af071](https://github.com/Jevzo/ogcloud/commit/10af07125eec68267ebdec071c086b2887ee981e))
* pictures and videos on cases ([#170](https://github.com/Jevzo/ogcloud/issues/170)) ([58c34d4](https://github.com/Jevzo/ogcloud/commit/58c34d4eb07242300ea2354b8983b4cb3c56b465))
* **sdk:** plugins ask, report and punish ([#173](https://github.com/Jevzo/ogcloud/issues/173)) ([1f71939](https://github.com/Jevzo/ogcloud/commit/1f71939cb510754e92d30a34f52a4b396c732650))
* second accounts, export and erasure ([#171](https://github.com/Jevzo/ogcloud/issues/171)) ([7fa2e3b](https://github.com/Jevzo/ogcloud/commit/7fa2e3bcb5a508bc772a355e0fdf23eb89421106))


### Bug Fixes

* what the moderation's security review found ([#174](https://github.com/Jevzo/ogcloud/issues/174)) ([1ef6c72](https://github.com/Jevzo/ogcloud/commit/1ef6c7250bb75fb0e28dda44d3a3ccc0eb51f355))

## [2.0.0-alpha.17](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.16...v2.0.0-alpha.17) (2026-12-29)


### Features

* **docs:** every call of the web API has its place in the docs ([#160](https://github.com/Jevzo/ogcloud/issues/160)) ([5d5ab29](https://github.com/Jevzo/ogcloud/commit/5d5ab290d799d0a3cab9bb7ed1a48e50c8769538))
* licence texts for everything OgCloud hands out ([#162](https://github.com/Jevzo/ogcloud/issues/162)) ([cd89e66](https://github.com/Jevzo/ogcloud/commit/cd89e66b4ebc3a1d6537b3e3cdcd356f4b5202eb))
* mutes, kicks and bans by templates or freely ([#165](https://github.com/Jevzo/ogcloud/issues/165)) ([93b0c09](https://github.com/Jevzo/ogcloud/commit/93b0c09f0fbfaf6239b019455cf7cfc21ed9e399))
* players report each other, and the team works on cases ([#167](https://github.com/Jevzo/ogcloud/issues/167)) ([f77bfb9](https://github.com/Jevzo/ogcloud/commit/f77bfb9dad6f0e217f039dde3550d0e490a4fe6f))
* portals that move players, and /hub ([#164](https://github.com/Jevzo/ogcloud/issues/164)) ([0717c11](https://github.com/Jevzo/ogcloud/commit/0717c113e34c7e5d87e0d7529810a51f85b34cc2))
* punishments and notes in the dashboard ([#166](https://github.com/Jevzo/ogcloud/issues/166)) ([0535a31](https://github.com/Jevzo/ogcloud/commit/0535a311d8c3d668a130178f155a3d013664c08c))


### Bug Fixes

* **docs:** the README finds the mascot again ([d25f9fb](https://github.com/Jevzo/ogcloud/commit/d25f9fbfa1c27d434c18d70f19e7b743b9bce367))
* **landing:** the evening's texts stand below their own columns ([73858f8](https://github.com/Jevzo/ogcloud/commit/73858f8eb8ac020f963e786a8f5ba37e6cb62a70))

## [2.0.0-alpha.16](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.15...v2.0.0-alpha.16) (2026-12-28)


### Features

* a public demo of the dashboard ([#158](https://github.com/Jevzo/ogcloud/issues/158)) ([eca744b](https://github.com/Jevzo/ogcloud/commit/eca744b94b5060c570ceb6ff43e5a87236b85abb))


### Bug Fixes

* **desktop:** the update test waits for its own server ([80fa680](https://github.com/Jevzo/ogcloud/commit/80fa680c556739d0f6a5c40038c653c67784339e))
* **testing:** k3s test containers no longer die in the kubelet's start ([0171f1d](https://github.com/Jevzo/ogcloud/commit/0171f1d42e1148b1682f4d5276bcaa98f1b63ef5))

## [2.0.0-alpha.15](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.14...v2.0.0-alpha.15) (2026-12-27)


### Features

* audit in-game commands, drop the network's version name ([#154](https://github.com/Jevzo/ogcloud/issues/154)) ([1938ccf](https://github.com/Jevzo/ogcloud/commit/1938ccf15e4e5181d1205931a9645b708826df1a))
* the dashboard shows servers' TPS and memory ([#156](https://github.com/Jevzo/ogcloud/issues/156)) ([3fc1d7d](https://github.com/Jevzo/ogcloud/commit/3fc1d7d9d835ce83b8d7746266ce410b522922fc))
* the landing page at ogcloud.dev ([#157](https://github.com/Jevzo/ogcloud/issues/157)) ([883124a](https://github.com/Jevzo/ogcloud/commit/883124a0d580a07f8d228458f7815aa73facd1c3))


### Bug Fixes

* **landing:** browsers no longer keep a missing file for a year ([0d946da](https://github.com/Jevzo/ogcloud/commit/0d946da53590f9dc95a18049f0a6acdf9dc479b9))

## [2.0.0-alpha.14](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.13...v2.0.0-alpha.14) (2026-12-27)


### Features

* **desktop:** add the desktop app ([#150](https://github.com/Jevzo/ogcloud/issues/150)) ([68f7766](https://github.com/Jevzo/ogcloud/commit/68f7766f5a89c86fe4b99ec346ebf9fc37b8a399))
* **k3s:** install a published release without building ([#152](https://github.com/Jevzo/ogcloud/issues/152)) ([c0ff96c](https://github.com/Jevzo/ogcloud/commit/c0ff96cac6beeaa4d8a346e58a76bab1e9e1f397))


### Bug Fixes

* **controller:** drop a ViaVersion setting that never worked ([7adb0e0](https://github.com/Jevzo/ogcloud/commit/7adb0e0c837cb84aa6e34a1c97cc203804c823dc))

## [2.0.0-alpha.13](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.12...v2.0.0-alpha.13) (2026-12-26)


### Features

* save servers' files in parts, and only what changed ([#147](https://github.com/Jevzo/ogcloud/issues/147)) ([e2b17e9](https://github.com/Jevzo/ogcloud/commit/e2b17e97cb2c7f4a94304a97db4893f2c33357fa))


### Bug Fixes

* keep players, worlds and secrets safe (review, part 1) ([#142](https://github.com/Jevzo/ogcloud/issues/142)) ([6509bbd](https://github.com/Jevzo/ogcloud/commit/6509bbd94c8140d819d07867e27aab12a4de7d3e))
* low findings of the codebase review (part 3) ([#144](https://github.com/Jevzo/ogcloud/issues/144)) ([07c085d](https://github.com/Jevzo/ogcloud/commit/07c085dec8754218af8c8e8e67506329241f5bca))
* medium findings of the codebase review (part 2) ([#143](https://github.com/Jevzo/ogcloud/issues/143)) ([771f63b](https://github.com/Jevzo/ogcloud/commit/771f63bc60cf0b036461995fdda02bc9dad1664b))
* what the review before alpha.13 found ([#148](https://github.com/Jevzo/ogcloud/issues/148)) ([aeddfc8](https://github.com/Jevzo/ogcloud/commit/aeddfc8606b685495fa255a6cbbeca6aef7ffaba))

## [2.0.0-alpha.12](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.11...v2.0.0-alpha.12) (2026-12-25)


### Features

* **web:** keep the sidebar's labels always in view ([41f2ccc](https://github.com/Jevzo/ogcloud/commit/41f2ccc14bd23e4f5ea88608f53f824e56906192))


### Bug Fixes

* **api:** keep a login whose refresh answer never arrived ([c5aa572](https://github.com/Jevzo/ogcloud/commit/c5aa5720685fca7f3756ed3e79921e57bbac1175))
* **controller:** let a token rotation outlast Infisical's cache ([490ba2b](https://github.com/Jevzo/ogcloud/commit/490ba2b7796f3e7f33f85d29650de22b784d8346))
* **velocity:** let joining players into a lobby that just emptied ([3c1a656](https://github.com/Jevzo/ogcloud/commit/3c1a6560ca62694831f4002cc72de4bd1e25e06f))
* **web:** refuse a new group without a runtime in the form ([6a2bff3](https://github.com/Jevzo/ogcloud/commit/6a2bff38df381f5bbbf9c524f9bb6512515ac98b))

## [2.0.0-alpha.11](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.10...v2.0.0-alpha.11) (2026-12-24)


### Features

* choose the server icon in the dashboard ([#138](https://github.com/Jevzo/ogcloud/issues/138)) ([badbb6a](https://github.com/Jevzo/ogcloud/commit/badbb6a54c2bb5a593eca80e65e9a4fbf82b0b3f))
* limits and repairs decided after the full review ([#140](https://github.com/Jevzo/ogcloud/issues/140)) ([a16d300](https://github.com/Jevzo/ogcloud/commit/a16d300a25e2da9ea442cc101a3890a949fd09a6))


### Bug Fixes

* **k3s:** stop opening node ports to the internet ([3571a56](https://github.com/Jevzo/ogcloud/commit/3571a5626aa010f608eedf6400842caa5f4e86ca))
* **velocity:** send players on when their server breaks off ([baaaa7a](https://github.com/Jevzo/ogcloud/commit/baaaa7a67e0e66c6ba9253dcbbdeaa17cb030c67))
* **velocity:** send players on when their server closes under them ([6c66ec5](https://github.com/Jevzo/ogcloud/commit/6c66ec59c85dca30f427bc907220fe7ed268305e))
* **velocity:** try each dead server once when sending players on ([7d89e01](https://github.com/Jevzo/ogcloud/commit/7d89e01a21db27122c0acd94a122e4a154397041))
* what the full review found ([#139](https://github.com/Jevzo/ogcloud/issues/139)) ([1224705](https://github.com/Jevzo/ogcloud/commit/12247052397fa943e83bfc68771f783532abcd92))

## [2.0.0-alpha.10](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.9...v2.0.0-alpha.10) (2026-12-24)


### Features

* let Bedrock players join through Geyser ([#134](https://github.com/Jevzo/ogcloud/issues/134)) ([0199358](https://github.com/Jevzo/ogcloud/commit/01993582f9cf26b507bba5255af7571a15f2982f))
* **web:** set batch size, move or kick everyone on a server ([#136](https://github.com/Jevzo/ogcloud/issues/136)) ([e59933a](https://github.com/Jevzo/ogcloud/commit/e59933a2dea32385a09def34d0b54cb3773d75a9))


### Bug Fixes

* **paper:** answer clicks on NPCs on Minecraft 26 ([eaa4c26](https://github.com/Jevzo/ogcloud/commit/eaa4c2675c86974055347ffc3c0656e09596c991))
* **paper:** show NPCs after a respawn or a teleport ([e0f38ef](https://github.com/Jevzo/ogcloud/commit/e0f38efeb200114c409d2406c44e71f90748be40))
* **proxy:** stop 1.8.8 servers from filling a proxy's memory ([cb9e782](https://github.com/Jevzo/ogcloud/commit/cb9e78279cbe8c07e1723cdf12ce3ade8a5c9498))
* **velocity:** keep a stopping server's version for joining players ([6620ee1](https://github.com/Jevzo/ogcloud/commit/6620ee184c6a1b36fdfc6e94cf6c7afdf8baa97f))
* **velocity:** send players on when their server stops mid-join ([2967d6b](https://github.com/Jevzo/ogcloud/commit/2967d6b4b72ef95b5181c43fb302461b87c46914))
* **web:** name memory minimums, worlds and heap flags exactly ([c09911b](https://github.com/Jevzo/ogcloud/commit/c09911b8d94d804767e3c103d22a68e490e10297))
* **web:** save even while a text is still being checked ([9c34c26](https://github.com/Jevzo/ogcloud/commit/9c34c26a0e73766580cd18ca3082e6fe0a155e42))

## [2.0.0-alpha.9](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.8...v2.0.0-alpha.9) (2026-12-23)


### Features

* **web:** import modpacks from the dashboard ([#132](https://github.com/Jevzo/ogcloud/issues/132)) ([2dac63d](https://github.com/Jevzo/ogcloud/commit/2dac63d8afef88a6cac0053893331fd45aa3f7f6))


### Bug Fixes

* **images:** return freed native memory, proxies need 768 MiB ([#131](https://github.com/Jevzo/ogcloud/issues/131)) ([43574cf](https://github.com/Jevzo/ogcloud/commit/43574cf81a1f0d37fed8e0be3f8bde395a97b564))
* **paper:** send rank teams as packets, not scoreboards ([#130](https://github.com/Jevzo/ogcloud/issues/130)) ([29044d4](https://github.com/Jevzo/ogcloud/commit/29044d46e6422aca8878937da6119228fb48662b))

## [2.0.0-alpha.8](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.7...v2.0.0-alpha.8) (2026-12-23)


### Features

* import CurseForge server packs as templates ([#129](https://github.com/Jevzo/ogcloud/issues/129)) ([da65364](https://github.com/Jevzo/ogcloud/commit/da6536405129681cba92a2934cacb989e91eb671))
* import Modrinth modpacks as templates ([#126](https://github.com/Jevzo/ogcloud/issues/126)) ([3721a33](https://github.com/Jevzo/ogcloud/commit/3721a33ec7497215aeee2eb05dab177cb98137f0))


### Bug Fixes

* **images:** leave 700 MB of a server's memory beside its heap ([e4ad286](https://github.com/Jevzo/ogcloud/commit/e4ad286f265f8e93ec33dab4d6b30e19f0ea2851))

## [2.0.0-alpha.7](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.6...v2.0.0-alpha.7) (2026-12-22)


### Bug Fixes

* **fabric:** build the mod on Linux arm64 ([932d96f](https://github.com/Jevzo/ogcloud/commit/932d96ff5e816b53a8556367395eb795228b7013))

## [2.0.0-alpha.6](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.5...v2.0.0-alpha.6) (2026-12-22)


### Features

* **fabric:** run OgCloud on Fabric 26.3 ([#123](https://github.com/Jevzo/ogcloud/issues/123)) ([588a97e](https://github.com/Jevzo/ogcloud/commit/588a97e3bc6cdf48f6355cd90e4f6d185636d1be))
* **neoforge:** run OgCloud on NeoForge 26.3 ([#124](https://github.com/Jevzo/ogcloud/issues/124)) ([291da1a](https://github.com/Jevzo/ogcloud/commit/291da1ab4d75570da4e3497d2bf610e1e5f3ea31))
* **paper:** run OgCloud on Folia 26.3 ([#121](https://github.com/Jevzo/ogcloud/issues/121)) ([a473697](https://github.com/Jevzo/ogcloud/commit/a473697f8d483c294e557ff4e82f235ff9b91b46))


### Bug Fixes

* **controller:** log why a server ended on its own ([59f04d8](https://github.com/Jevzo/ogcloud/commit/59f04d8211af414b8289fa9fe812f08d42ecce30))
* **images:** give backend heaps 65% of the memory limit ([9750642](https://github.com/Jevzo/ogcloud/commit/975064215799d8d95435f1c9de582e24f4280cc8))

## [2.0.0-alpha.5](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.4...v2.0.0-alpha.5) (2026-12-21)


### Features

* **terraform:** add the Hetzner modules, example and envs/prod ([#116](https://github.com/Jevzo/ogcloud/issues/116)) ([baef551](https://github.com/Jevzo/ogcloud/commit/baef5512b580c06ffa3ccc2f4250364392a09c27))


### Bug Fixes

* **api:** keep the contract's required lists on springdoc 3.3.0 ([#120](https://github.com/Jevzo/ogcloud/issues/120)) ([18a410a](https://github.com/Jevzo/ogcloud/commit/18a410aeced71ac838cff38d243a41b33e0a7a9a))

## [2.0.0-alpha.4](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.3...v2.0.0-alpha.4) (2026-12-20)


### Bug Fixes

* **go:** update gomod non-major ([#101](https://github.com/Jevzo/ogcloud/issues/101)) ([c2e063f](https://github.com/Jevzo/ogcloud/commit/c2e063f8dfb7e74e0cbac03978b08a534450c0a3))
* **jvm:** update gradle non-major ([#94](https://github.com/Jevzo/ogcloud/issues/94)) ([3c6f379](https://github.com/Jevzo/ogcloud/commit/3c6f3791a050c1378730b5540b317377b7328574))

## [2.0.0-alpha.3](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.2...v2.0.0-alpha.3) (2026-12-19)


### Bug Fixes

* CloudNativePG 1.31 CONNECT grant and forced CRD manifests ([#92](https://github.com/Jevzo/ogcloud/issues/92)) ([a2b30ef](https://github.com/Jevzo/ogcloud/commit/a2b30ef6ab5a1ec67a1d5297ca72e5139dbb96a2))
* **go:** update gomod non-major ([#70](https://github.com/Jevzo/ogcloud/issues/70)) ([f230ad7](https://github.com/Jevzo/ogcloud/commit/f230ad7bc28015727e4fb940405c1f44c2f01120))
* **go:** update gomod non-major ([#85](https://github.com/Jevzo/ogcloud/issues/85)) ([f1b8505](https://github.com/Jevzo/ogcloud/commit/f1b850533d5b95837cfa972c1ba49b96766ffc69))
* **jvm:** update gradle non-major ([#66](https://github.com/Jevzo/ogcloud/issues/66)) ([4362f95](https://github.com/Jevzo/ogcloud/commit/4362f951a9e33e5fb5a7d0acd8bd149cd611ccce))
* **jvm:** update gradle non-major ([#81](https://github.com/Jevzo/ogcloud/issues/81)) ([d46a675](https://github.com/Jevzo/ogcloud/commit/d46a675923e00ad22472b402103ca76efe06cddf))

## [2.0.0-alpha.2](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.1...v2.0.0-alpha.2) (2026-11-20)


### Features

* **api-client:** add query hooks, zod schemas and msw mocks ([d55c5c7](https://github.com/Jevzo/ogcloud/commit/d55c5c74e578525d9a5490fd6a0429f1fa08b079))
* **api-client:** allow anonymous calls through the React connection ([49d12c9](https://github.com/Jevzo/ogcloud/commit/49d12c9932ec9f0c1bd84d956658c11e185388c1))
* **api:** ask for the password before starting an authenticator ([4ead01b](https://github.com/Jevzo/ogcloud/commit/4ead01b2646a8692a8b0987491a077d611a95590))
* **api:** filter online players by server ([caffba4](https://github.com/Jevzo/ogcloud/commit/caffba4a676fb2eee4f3eb841e8ca3bee5515f1e))
* **api:** filter the audit log by actor, action, target and time ([01f1326](https://github.com/Jevzo/ogcloud/commit/01f1326b392632ecbf4760e956b651e511950415))
* **api:** list and manage one's own passkeys and logins ([4c465fc](https://github.com/Jevzo/ogcloud/commit/4c465fc0d4d97b5057e958beb069452a5f044744))
* **api:** move the Minecraft link rule to owner-only sign-in rules ([64f0621](https://github.com/Jevzo/ogcloud/commit/64f062111f891a3d94a7d21ae4e579af66e3f903))
* **api:** name a text field's placeholders in its preview ([453523a](https://github.com/Jevzo/ogcloud/commit/453523a87e0c9ce6469ddedd1b9e3b67db59c60b))
* **api:** name servers in their view as players see them ([4c784ac](https://github.com/Jevzo/ogcloud/commit/4c784acd9bd8d6b7234b9cb8eed667417e384696))
* **api:** preview in-game texts for the dashboard ([850a39d](https://github.com/Jevzo/ogcloud/commit/850a39d1556f4a58a7e6c6e00702319a576f7c78))
* **api:** search online players by name prefix ([7d97d71](https://github.com/Jevzo/ogcloud/commit/7d97d7142c14dc5fff42a06ba750246bf15ae715))
* **api:** send the login pages with a strict CSP and a fresh nonce ([3735210](https://github.com/Jevzo/ogcloud/commit/37352103dd852f75b736a240fb64f9425431ea8e))
* **api:** serve a 24-hour load history sampled by the controller ([fe1210c](https://github.com/Jevzo/ogcloud/commit/fe1210c147bd4bfc069afb41007ed20ac2baa1d6))
* **api:** serve branded login pages built from the web app ([d913959](https://github.com/Jevzo/ogcloud/commit/d91395996087d8f1f2681902922888bc42e9bbd1))
* **api:** text previews fill placeholders with given values ([d1e684a](https://github.com/Jevzo/ogcloud/commit/d1e684a2084fa8b43340f79b616e7d98dd8df9b8))
* **api:** text previews fill placeholders with given values ([4c8196a](https://github.com/Jevzo/ogcloud/commit/4c8196a03914888985117867527d7b747f4e45fe))
* **api:** token refreshes get a rate limit bucket of their own ([f04a25c](https://github.com/Jevzo/ogcloud/commit/f04a25ce2cd2bdf395518df51226094b98b96ec3))
* **auth:** add the apps' PKCE sign-in client ([54b51bb](https://github.com/Jevzo/ogcloud/commit/54b51bb87d87356cb9fc6d4b17455e373a966e6b))
* **chart:** add Grafana dashboards for pod logs and traces ([b368fe5](https://github.com/Jevzo/ogcloud/commit/b368fe5f07f8e31d04f90f371e1fba788ee59702))
* **chart:** let game backends reach public :443 like proxies ([1b95be3](https://github.com/Jevzo/ogcloud/commit/1b95be307fc2426dacd2571f1306df926ecd6f66))
* **chart:** optionally publish Grafana at a host of its own ([33e1844](https://github.com/Jevzo/ogcloud/commit/33e1844071d4452be1373861ead67d4762f73d6b))
* **chart:** restart workloads when their synced secrets change ([b0a3d4c](https://github.com/Jevzo/ogcloud/commit/b0a3d4c752be5f8660d33ff01b2285a17377a4c6))
* **chart:** run the dashboard behind the public Gateway's catch-all ([c65ef7b](https://github.com/Jevzo/ogcloud/commit/c65ef7b2f1ffdd0dd1eaf4d63fde0d1a9548b838))
* **images:** admit mc-heads.net images in the web CSP ([9937e66](https://github.com/Jevzo/ogcloud/commit/9937e6636f06b3a28bb9ff9eaf2497614895f500))
* **images:** serve the dashboard from a Caddy image with a strict CSP ([16639c1](https://github.com/Jevzo/ogcloud/commit/16639c15dcb3d2ff0a69959b26365906b3a1b357))
* **login:** add passkeys from a page that needs a full sign-in ([df21585](https://github.com/Jevzo/ogcloud/commit/df215859dc6aa20afbf5bdfd2ef46d1c36b65bce))
* **sdk:** kick players, a backend only its own ([a153e28](https://github.com/Jevzo/ogcloud/commit/a153e28bdc732cf517f746cbac923245168cb7fd))
* show in-game texts in the tag format, with gradients ([2c59fcd](https://github.com/Jevzo/ogcloud/commit/2c59fcd67d5d47ef98338cbd9af1648e369cb789))
* **text:** add the in-game tag format with its renderers ([6203f32](https://github.com/Jevzo/ogcloud/commit/6203f3288b44450b9de086b35512120ee2e974ef))
* **text:** name each stored text's placeholders and render status JSON ([ef06946](https://github.com/Jevzo/ogcloud/commit/ef06946f6db4be770233271cc59f3491b10d0e0a))
* **tokens:** add a scrim that dims the page in both themes ([c790ee1](https://github.com/Jevzo/ogcloud/commit/c790ee12eb35fca0e396c1bdd4e726a82c1def32))
* **tokens:** add a small type style and utility name lists ([c4342f6](https://github.com/Jevzo/ogcloud/commit/c4342f6bd588ca789b4e77dd1d8d1c1687f2e27b))
* **tokens:** add QR colours, wordmark and game type, small radii ([231c97e](https://github.com/Jevzo/ogcloud/commit/231c97e3361205f9143f507baec1f112a622deeb))
* **tokens:** add the design tokens and their stylesheet ([f25ea65](https://github.com/Jevzo/ogcloud/commit/f25ea652edbed7088d65b8fa007002f3332a641d))
* **ui:** add tabs for sections of one page ([7cc8dee](https://github.com/Jevzo/ogcloud/commit/7cc8deeef354342489617a1687d6138ab4b9dd5d))
* **ui:** add the dashboard's component kit and sheet ([92a9db4](https://github.com/Jevzo/ogcloud/commit/92a9db4d1082754abab9bd62045b3075ea3e1aec))
* **ui:** charts fade into new data instead of jumping ([aca1058](https://github.com/Jevzo/ogcloud/commit/aca105825366cd2dafd902edcceab9bc28b8f87e))
* **ui:** date placeholders for filters and progress meters ([2efbb21](https://github.com/Jevzo/ogcloud/commit/2efbb219947f60b0d5eeb27279b0deef9796b113))
* **ui:** give inserted styles the page's CSP nonce ([01b7f06](https://github.com/Jevzo/ogcloud/commit/01b7f062a5ddcc29ea093de869d31f352cfbc43a))
* **ui:** Ink & Honey tokens with the guidelines' type, motion, effects ([0fe1432](https://github.com/Jevzo/ogcloud/commit/0fe1432e33a0768b382c8b13ae141a688d1021af))
* **ui:** let long dialogs scroll between title and actions ([46fd342](https://github.com/Jevzo/ogcloud/commit/46fd342f2cadc9abbaad4e90b6977b002e8590a2))
* **ui:** split game text where Minecraft's line splitter does ([8d62f2a](https://github.com/Jevzo/ogcloud/commit/8d62f2ad7945e30e31933f19bdb249aeec5ed6e3))
* **web:** activity filters as chips and a read-only audit drawer ([d93faac](https://github.com/Jevzo/ogcloud/commit/d93faacf885cee43cea3d9733e3327447901319c))
* **web:** add the dashboard shell with sign-in and live events ([b022921](https://github.com/Jevzo/ogcloud/commit/b022921770921824cc4c1c9e74b9a3469c1c6f6b))
* **web:** apply the 1920 review: density, filters, widths, pages ([382055c](https://github.com/Jevzo/ogcloud/commit/382055c14e4fd20e4f731764e10fb4d768605ee8))
* **web:** attached sidebar, glass top bar with a way back, ⌘K recents ([9c7c50f](https://github.com/Jevzo/ogcloud/commit/9c7c50f4995ed8f5c50243c913af1c6f8f7c6eb0))
* **web:** build the overview with live counts and a day of players ([2597c75](https://github.com/Jevzo/ogcloud/commit/2597c752d417858a89c36d05e4a41de2bbaa77e5))
* **web:** charts fade and draw in; group side panel leads with KPIs ([e2478e0](https://github.com/Jevzo/ogcloud/commit/e2478e0a8b3caea33d3aa2bdb7f7f1c1c7c67d3b))
* **web:** edit permission groups with in-game previews ([c0b02e2](https://github.com/Jevzo/ogcloud/commit/c0b02e29f25e09888d48012b8a67e3bfdcf2a047))
* **web:** edit the network's texts, player settings and runtimes ([4ccbae8](https://github.com/Jevzo/ogcloud/commit/4ccbae806a107a50a5428ebd34c536592a26a4a7))
* **web:** editor pages fit their form; create pages get side panels ([4662c2b](https://github.com/Jevzo/ogcloud/commit/4662c2ba5aec69f8fb7c62549bf0d2d111197767))
* **web:** every list opens its rows in a drawer; ranks show in game ([54b9879](https://github.com/Jevzo/ogcloud/commit/54b987977f212761e157c82230a3440ff27aba21))
* **web:** labelled privacy searches and permission add row ([0855289](https://github.com/Jevzo/ogcloud/commit/0855289b1cc8b9c01c745bd9b6eda3715fbdb793))
* **web:** link a server's group to the group's page ([1df48a7](https://github.com/Jevzo/ogcloud/commit/1df48a7800392517c866de272047a561ad742be7))
* **web:** list live servers and show each with its actions ([1e89309](https://github.com/Jevzo/ogcloud/commit/1e8930986f8427bfed0a0c3a26037047927939db))
* **web:** list players and set ranks, move and kick them ([1ecc35f](https://github.com/Jevzo/ogcloud/commit/1ecc35f4a4c0f86aea2265e5ca0d20b6c2abefac))
* **web:** manage a group's template versions in a tab ([f392fe5](https://github.com/Jevzo/ogcloud/commit/f392fe5b12284387476488ee3d073ce92dfdbf98))
* **web:** manage groups with in-place editing and a create page ([e46dda3](https://github.com/Jevzo/ogcloud/commit/e46dda346a7bb5070f24e82f219b6ef135674da9))
* **web:** manage NPCs with nametag previews and click transfers ([867dd9d](https://github.com/Jevzo/ogcloud/commit/867dd9dd0932e546c4bb08c33ce7b4c168b29dd5))
* **web:** manage users, roles, OAuth clients, privacy and the account ([8fdec87](https://github.com/Jevzo/ogcloud/commit/8fdec879e0279043a993216aa0c9711e2b8e5bfe))
* **web:** network preview follows the section being read ([9e35868](https://github.com/Jevzo/ogcloud/commit/9e35868de7223a76e6fb5522159843ce6b5d953d))
* **web:** numeric columns, exact times on hover, one identity card ([b0e4906](https://github.com/Jevzo/ogcloud/commit/b0e4906e8b8265cd4eabaa11fb8840a67b95922f))
* **web:** overview leads with KPI tiles; kit gains drawer and filters ([ff5739d](https://github.com/Jevzo/ogcloud/commit/ff5739d18b986ad8eb1e8c0bfb09e23d5b7f5d0d))
* **web:** rework the player page around the player's skin ([af01dc9](https://github.com/Jevzo/ogcloud/commit/af01dc9b2b076cb1ba2137080fd6c9c067c406d3))
* **web:** servers get filter chips, a drawer and their players listed ([884b343](https://github.com/Jevzo/ogcloud/commit/884b343b147ec1d5fb89e020e82d5a730c37801e))
* **web:** set up a fresh install: token, owner, EULA, starter groups ([2ea5cdf](https://github.com/Jevzo/ogcloud/commit/2ea5cdffd9e7ffc06fef377cee5a04d2049fd6e1))
* **web:** show activity: changes, scaling, jobs and alerts ([d23e52e](https://github.com/Jevzo/ogcloud/commit/d23e52eade9aef96f32dc40e61cd27e3bbde9736))
* **web:** sign-in rules card on Users, gone from Network ([3a5e556](https://github.com/Jevzo/ogcloud/commit/3a5e5560534bf5f2d154642c7764a6aba7715553))
* **web:** skeletons shaped like their data; no page subtitles ([8b3f009](https://github.com/Jevzo/ogcloud/commit/8b3f0092a6534a865481448e5c3993b59d331a91))
* **web:** the player's skin stands in a box across the page ([fa23374](https://github.com/Jevzo/ogcloud/commit/fa23374f7ccb86836df41b25c4549fd762bb04fa))
* **web:** the rank tile shows the player's whole tablist entry ([c1143ab](https://github.com/Jevzo/ogcloud/commit/c1143abb8e67e92bb289ef15f899fa59c7062a65))
* **web:** wider section gaps, honey highlights, kept failure toasts ([662765c](https://github.com/Jevzo/ogcloud/commit/662765c71ebc28a0edd2426da6032cc2c26e2713))


### Bug Fixes

* **api-client:** generate from an empty folder so old models go ([65e11b8](https://github.com/Jevzo/ogcloud/commit/65e11b8a2a3f36240467e16a22bee6d208cb91a6))
* **api:** end live-update streams the container has not already ended ([79a1357](https://github.com/Jevzo/ogcloud/commit/79a1357cd12707b01ca771a62316c07413f264cf))
* **api:** harden factor removal, login sessions and sign-in limits ([412ad6f](https://github.com/Jevzo/ogcloud/commit/412ad6fe12fa9299d517b6c0e72c72c65df5eb42))
* **api:** read back passkey sign-ins when their code is redeemed ([be437bf](https://github.com/Jevzo/ogcloud/commit/be437bf7faf18fa24296c5cc398b64e3b64ff905))
* **api:** refreshes that bring a client secret keep the strict limit ([8c21dd1](https://github.com/Jevzo/ogcloud/commit/8c21dd1c15328474b16ad6608bb26d780fd6b058))
* **api:** refuse a wrong setup token with 403 and a reason ([1968328](https://github.com/Jevzo/ogcloud/commit/19683284d0ad1c03db505c59d91bfb0757aedde3))
* **api:** refuse new live-update streams while shutting down ([11cad04](https://github.com/Jevzo/ogcloud/commit/11cad044d65326ca2308345628454f4bedcde3a2))
* **api:** refuse Spring's passkey removal, which skipped the password ([5231474](https://github.com/Jevzo/ogcloud/commit/5231474a7fb337a8d722bb0a94625e7558efca82))
* **api:** serve the OpenAPI contract only in the API's tests ([7270922](https://github.com/Jevzo/ogcloud/commit/7270922338b477798c93a0926c77616bbd4ea22e))
* **api:** treat a login session that lost its creation time as gone ([d6f4a3f](https://github.com/Jevzo/ogcloud/commit/d6f4a3f12c1ef7329a12066905bb10760e97b7c3))
* **auth:** end the login session on sign-out without an ID token ([602f569](https://github.com/Jevzo/ogcloud/commit/602f569d5c86dce05f61f35a985fb75daaaaba1c))
* **auth:** keep the login on a failed sign-out; sign out other tabs ([e28ffcc](https://github.com/Jevzo/ogcloud/commit/e28ffcc01eec0c9984571e59ad7144741a47020e))
* **auth:** sign out under the refresh lock and say why sign-ins fail ([e4f5381](https://github.com/Jevzo/ogcloud/commit/e4f5381249fb3e8a121a278520d9a08ee48c6c01))
* **auth:** store a new sign-in under the refresh lock ([221fa1a](https://github.com/Jevzo/ogcloud/commit/221fa1a77b298ec76615c8fe74ad4735324e0913))
* **bootstrap:** publish the identities once every secret is written ([a1203c3](https://github.com/Jevzo/ogcloud/commit/a1203c332156980b0a105183a90dc77c96970b5c))
* **chart:** filter the traces dashboard by each trace's root span ([d1bbb65](https://github.com/Jevzo/ogcloud/commit/d1bbb65e779be4036433766a71c5436596cf6fb1))
* **chart:** let the root hook outrank game servers once it can ([69e4d7a](https://github.com/Jevzo/ogcloud/commit/69e4d7add9e2e9f94bbbd0cc4d98736613416a90))
* **chart:** probe Infisical's TLS sidecar on its own status port ([02bb606](https://github.com/Jevzo/ogcloud/commit/02bb606733d80b8d90596f32d13a4db671975115))
* **chart:** ship the SeaweedFS chart that Chart.lock pins ([5d8e86f](https://github.com/Jevzo/ogcloud/commit/5d8e86f4a79f5ce707d6bc33df1f86df9565c69e))
* **ci:** check no commits on runs by hand and new branches ([8be33b0](https://github.com/Jevzo/ogcloud/commit/8be33b02b36d343d5219098a7ccac2402af4e256))
* **controller:** do not drain a group while a job rolls its servers ([c974deb](https://github.com/Jevzo/ogcloud/commit/c974deb7bf724201aa94a76f3d56e0cf87aacbe6))
* **controller:** report each invalid server-list text once ([51a52bc](https://github.com/Jevzo/ogcloud/commit/51a52bc48326f5acdfd5352fad83837cbf362412))
* **deploy:** give Grafana's first start time to migrate its database ([e13973e](https://github.com/Jevzo/ogcloud/commit/e13973e90f6f9afbaf9a55a198357a756457ea5b))
* **deploy:** let kube-prometheus-stack leave its CRDs to the manifest ([b0dfe46](https://github.com/Jevzo/ogcloud/commit/b0dfe46de04ad23be4b1b03763133ea6800910a7))
* **gateway:** scope node kicks and refuse whole-server transfers ([c1b4c53](https://github.com/Jevzo/ogcloud/commit/c1b4c53d49527aed616f076cdd0887cb48f07a50))
* **go:** update gomod non-major ([#18](https://github.com/Jevzo/ogcloud/issues/18)) ([d2eb1dd](https://github.com/Jevzo/ogcloud/commit/d2eb1dd620097e16130aced271aab80a89882d39))
* **go:** update gomod non-major ([#31](https://github.com/Jevzo/ogcloud/issues/31)) ([dfb1998](https://github.com/Jevzo/ogcloud/commit/dfb19989cbd1ed95a115772f760144436834da22))
* **go:** update gomod non-major ([#39](https://github.com/Jevzo/ogcloud/issues/39)) ([74feeaf](https://github.com/Jevzo/ogcloud/commit/74feeaf931305ae2a62de866be7e010829de0bec))
* **go:** update gomod non-major ([#63](https://github.com/Jevzo/ogcloud/issues/63)) ([53dac06](https://github.com/Jevzo/ogcloud/commit/53dac068e183a78c7c49ac2bca06337846b22e5d))
* **go:** update module github.com/moby/moby/api to v1.57.0 ([#57](https://github.com/Jevzo/ogcloud/issues/57)) ([574c575](https://github.com/Jevzo/ogcloud/commit/574c575a465b1865ff6709b05dcac12c5f24680f))
* **jvm:** update dependency io.papermc.paper:paper-api to v26.3.build.248-stable ([#37](https://github.com/Jevzo/ogcloud/issues/37)) ([3752c07](https://github.com/Jevzo/ogcloud/commit/3752c070815e96ac1fa71eb31adb00d6de9fcb8a))
* **jvm:** update dependency software.amazon.awssdk:bom to v2.57.13 ([#41](https://github.com/Jevzo/ogcloud/issues/41)) ([1bd0933](https://github.com/Jevzo/ogcloud/commit/1bd0933a625e549535d2c06816b1a28b28e69145))
* **jvm:** update gradle non-major ([#15](https://github.com/Jevzo/ogcloud/issues/15)) ([dac1d33](https://github.com/Jevzo/ogcloud/commit/dac1d33dede4edfaf5c05ee28fc25289208be166))
* **jvm:** update gradle non-major ([#27](https://github.com/Jevzo/ogcloud/issues/27)) ([03991a7](https://github.com/Jevzo/ogcloud/commit/03991a73a5558f7cf6cc99380f1fd10969615c13))
* **jvm:** update gradle non-major ([#45](https://github.com/Jevzo/ogcloud/issues/45)) ([2370e74](https://github.com/Jevzo/ogcloud/commit/2370e74d7ed437338906aca2d1f9e36b89a8e54e))
* **jvm:** update gradle non-major ([#54](https://github.com/Jevzo/ogcloud/issues/54)) ([67f1ea7](https://github.com/Jevzo/ogcloud/commit/67f1ea7841c4dae62f1cf7d32725e0c6c31ae48b))
* **k3s:** skip pods being deleted in install.sh's last wait ([6679bf0](https://github.com/Jevzo/ogcloud/commit/6679bf09fb795a570a63eb352e5373cd536a6d5b))
* **k3s:** wait for each chart's newest release to be deployed ([ac2c593](https://github.com/Jevzo/ogcloud/commit/ac2c5933ce5b68ba1b60d4da6a59e163147942ce))
* **lb:** log status failures and warn while server-list texts lack ([77c451c](https://github.com/Jevzo/ogcloud/commit/77c451cbfa72b1a56fd2eecffcd1f94d6e04d854))
* **livestate:** skip unreadable load samples instead of failing ([f599256](https://github.com/Jevzo/ogcloud/commit/f5992564251845907ac43365bacdc72f4aef0d85))
* **persistence:** convert legacy section-sign codes in V5 too ([5db3dfa](https://github.com/Jevzo/ogcloud/commit/5db3dfa8a9f020c498b0ed1b50be169e71f8168b))
* **persistence:** keep code-only texts and literal resets through V5 ([78dd8ac](https://github.com/Jevzo/ogcloud/commit/78dd8ac31fd27a519d64032b9504a559067233fe))
* **text:** check texts on writes, cap them and code their errors ([44e2b55](https://github.com/Jevzo/ogcloud/commit/44e2b55b53c47e259eecf6593dfa3d2f304e54e8))
* **text:** leave no codes after a cut, drop empty NPC lines ([883d59c](https://github.com/Jevzo/ogcloud/commit/883d59c1889a5afbcbae7d0d88bc3b584d264132))
* **ui:** animate only transform and opacity; size side columns by token ([ce6b993](https://github.com/Jevzo/ogcloud/commit/ce6b9932daae57e3c80dde9a55cc25d6ad0a812f))
* **ui:** close toasts on time and show them on a surface card ([6f32e87](https://github.com/Jevzo/ogcloud/commit/6f32e879c97490936c2d4e6bf15e2cf5d78074b3))
* **ui:** failure toasts survive the cap; charts draw in for real data ([c0ee9e0](https://github.com/Jevzo/ogcloud/commit/c0ee9e037e43b6ca18714506fedad3f6ba21036c))
* **ui:** fit chart time labels to the width; take absent placeholders ([80c26de](https://github.com/Jevzo/ogcloud/commit/80c26de27ea44d3decba184d21e5bb46f19a8b87))
* **ui:** keep selected text visible in the tag editor and previews ([b98d0b9](https://github.com/Jevzo/ogcloud/commit/b98d0b9de8a673e0d1da8eea5f40b4361f82eeba))
* **ui:** keep switches, tab rules and empty states visible on the page ([0960daa](https://github.com/Jevzo/ogcloud/commit/0960daa92f96416da860fc016e78f80aaaae4b85))
* **web-image:** answer health checks without sending the page ([8db4ab3](https://github.com/Jevzo/ogcloud/commit/8db4ab3298b1f6898c9b259d4947ad6c6fe8606d))
* **web-image:** report healthy only while index.html is there ([1cd89bd](https://github.com/Jevzo/ogcloud/commit/1cd89bdca7013ddb45778759fc951f98b0aa7915))
* **web:** align permission rows and details; short names in search ([33266e2](https://github.com/Jevzo/ogcloud/commit/33266e2896745a008ff7e675da07217b4758527a))
* **web:** an offline player's two tiles share the row ([9639eac](https://github.com/Jevzo/ogcloud/commit/9639eace37e3a902cccad5e20ff28f0216a72142))
* **web:** check new ids with the contract's own patterns ([6bd129f](https://github.com/Jevzo/ogcloud/commit/6bd129f3b3bc225e521bc805a8204c4da7b45632))
* **web:** count players in whole numbers and say when nothing changed ([457bf31](https://github.com/Jevzo/ogcloud/commit/457bf3117e48ff67e441254d8e75335d60a81396))
* **web:** drawers slide out and follow their list; honest KPI baselines ([562e773](https://github.com/Jevzo/ogcloud/commit/562e7733fa2085bbe189e1e63e3bc3d2570c91ba))
* **web:** give the login dev server its own dependency cache ([113ec5e](https://github.com/Jevzo/ogcloud/commit/113ec5e1c286b00efa18f355ba81d11f0f1362c6))
* **web:** join the groups stroke; open scaling from the overview ([82d7792](https://github.com/Jevzo/ogcloud/commit/82d77926b7f8360766e8c5a947c33154def51a77))
* **web:** keep edits on refetch and fix the review's flow bugs ([8bf3e54](https://github.com/Jevzo/ogcloud/commit/8bf3e54434abca8e149d5f9b9c39106ef020d2f6))
* **web:** keep table rows on one line and cut long audit ids ([f91da3f](https://github.com/Jevzo/ogcloud/commit/f91da3fc6e98c49eb6b339a55ed28fd334a6d18d))
* **web:** keep the Activity tab in the URL as it changes ([864e2a4](https://github.com/Jevzo/ogcloud/commit/864e2a418ce24f8ddb55e778add809a5d7554c78))
* **web:** overview keeps no stale placeholder scaling entry ([370bc09](https://github.com/Jevzo/ogcloud/commit/370bc0973179f48a175e64507d885392296b387f))
* **web:** reload after stale saves, keep failed confirmations open ([e908f83](https://github.com/Jevzo/ogcloud/commit/e908f83d11066bdfa78897674d1adde855c7ee3d))
* **web:** send one sign-in redirect however many queries ask ([fb855cb](https://github.com/Jevzo/ogcloud/commit/fb855cb9375df8bca2e3caea54db7dfb28561a90))
* **web:** show group pages to roles without overview access ([52d56c9](https://github.com/Jevzo/ogcloud/commit/52d56c974212d045abefe877ceefe9d64a433ca0))
* **web:** show load failures, report errors and stop swallowing them ([102bcb8](https://github.com/Jevzo/ogcloud/commit/102bcb882762254bbc8d334a66add149a710cd33))
* **web:** signed-in devices keep no stale placeholder login ([6c5a238](https://github.com/Jevzo/ogcloud/commit/6c5a238203081f4ff40a80c03062a5eefc4ec071))
* **web:** start the screenshot runs' own dev servers, never reuse one ([932d994](https://github.com/Jevzo/ogcloud/commit/932d994762af5f4674586a05ebd09033dffff41d))


### Reverts

* **api:** text previews take no placeholder values ([df8fef6](https://github.com/Jevzo/ogcloud/commit/df8fef6724bc38850a4dd505cac3b45eddfc8a71))

## [2.0.0-alpha.1](https://github.com/Jevzo/ogcloud/compare/v2.0.0-alpha.0...v2.0.0-alpha.1) (2026-11-10)


### Bug Fixes

* **ci:** give the GHCR cleanup tag patterns its ReDoS check accepts ([441fe6f](https://github.com/Jevzo/ogcloud/commit/441fe6fa9b583e6be2ac237d0067e32a71b24030))
* **ci:** pass the Central secrets to the publish workflow ([2bd178e](https://github.com/Jevzo/ogcloud/commit/2bd178e0ce7f721bc38f55e90f748121f7e93738))
