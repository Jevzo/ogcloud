import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import caseDark from "../../../../docs/images/dashboard-case-dark.png";
import caseLight from "../../../../docs/images/dashboard-case-light.png";
import { THORSTEN } from "../diorama/figure.tsx";
import { Scene } from "../diorama/scene.tsx";
import { demoCasesUrl } from "../site.ts";
import { ActionLink } from "./actions.tsx";
import { Chat, type ChatLine } from "./chat.tsx";
import { Picture } from "./picture.tsx";

/** The report the picture of the dashboard shows too. */
const REPORT = {
  reporter: THORSTEN,
  player: "frostbyte",
  reason: "Spam",
  id: "119",
  moderator: "mira",
};
const REASONS = ["Cheating", "Insults", REPORT.reason];

/** What OgCloud says in the game, always behind its name. */
const told = (
  text: ChatLine["texts"][number],
  ...actions: ChatLine["texts"]
): ChatLine => ({
  texts: ["moderation.game.prefix", text, ...actions],
  values: REPORT,
});

/** Far enough apart for both names. */
const BOTH = [
  { name: REPORT.reporter, look: 0, x: 0, y: 2 },
  { name: REPORT.player, look: 5, x: 5, y: 0 },
];

const STEPS = [
  {
    id: "report",
    scene: <Scene group="lobby" people={BOTH} />,
    chats: [
      {
        reader: REPORT.reporter,
        lines: [
          { texts: ["moderation.said.spam"] },
          told("moderation.game.report.reasons"),
          ...REASONS.map((reason) => ({
            ...told("moderation.game.report.reason"),
            values: { reason },
          })),
          told("moderation.game.report.received"),
        ],
      },
    ],
  },
  {
    id: "take",
    scene: (
      <Scene
        group="bedwars"
        people={[{ name: REPORT.moderator, look: 2, x: 2, y: 1 }]}
      />
    ),
    chats: [
      {
        reader: REPORT.moderator,
        lines: [
          told(
            "moderation.game.case.reported",
            "moderation.game.case.action.take",
          ),
          told(
            "moderation.game.case.taken",
            "moderation.game.case.action.punish",
            "moderation.game.case.action.close",
            "moderation.game.case.action.release",
          ),
        ],
      },
    ],
  },
  {
    id: "end",
    scene: <Scene group="survival" people={BOTH} />,
    chats: [
      {
        reader: REPORT.reporter,
        lines: [told("moderation.game.report.handled")],
      },
      {
        reader: REPORT.player,
        lines: [
          { texts: ["moderation.said.muted"], values: REPORT },
          { texts: ["moderation.said.mutedUntil"] },
        ],
      },
    ],
  },
] as const satisfies {
  id: string;
  scene: ReactNode;
  chats: { reader: string; lines: ChatLine[] }[];
}[];

/** One report from the first message to the last, as everybody in it sees it, and the case it becomes. */
export function Moderation() {
  const { t } = useTranslation("landing");
  return (
    <section className="wide part">
      <h2 className="text-section">{t("moderation.title")}</h2>
      <div className="mt-3 flex flex-wrap items-end justify-between gap-x-14 gap-y-5">
        <p className="max-w-prose text-text-2">{t("moderation.lead")}</p>
        <ActionLink href={demoCasesUrl} kind="secondary">
          {t("moderation.demo")}
        </ActionLink>
      </div>
      <ol className="mt-9 grid gap-x-10 gap-y-14 lg:grid-cols-3 lg:grid-rows-[auto_auto_auto] lg:gap-y-0">
        {STEPS.map(({ id, scene, chats }) => (
          <li key={id} className="lg:row-span-3 lg:grid lg:grid-rows-subgrid">
            <div>
              <h3 className="text-subhead font-bold">
                {t(`moderation.steps.${id}.title`)}
              </h3>
              <p className="mt-1 max-w-prose text-text-2">
                {t(`moderation.steps.${id}.text`)}
              </p>
            </div>
            {scene}
            <div className="grid content-start gap-5">
              {chats.map((chat) => (
                <Chat key={chat.reader} {...chat} />
              ))}
            </div>
          </li>
        ))}
      </ol>
      <div className="mt-16 grid items-center gap-x-14 gap-y-8 lg:grid-cols-[3fr_2fr]">
        <Picture
          light={caseLight}
          dark={caseDark}
          alt={t("moderation.picture")}
        />
        <dl className="grid gap-7">
          {(["chat", "answer", "history"] as const).map((fact) => (
            <div key={fact}>
              <dt className="text-subhead font-bold">
                {t(`moderation.${fact}Title`)}
              </dt>
              <dd className="mt-1 max-w-prose text-text-2">
                {t(`moderation.${fact}`)}
              </dd>
            </div>
          ))}
        </dl>
      </div>
    </section>
  );
}
