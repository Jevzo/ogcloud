import { Button, Card, Checkbox, PageHeader, Switch } from "@ogcloud/ui";
import { ChevronLeft } from "lucide-react";
import { useCallback, useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { type AllSettings, app, type Network, type Wishes } from "./app.ts";
import { useFailureToast } from "./failure-toast.ts";
import { showPage } from "./own-page.ts";

const KINDS = [
  "alerts",
  "failedJobs",
  "reports",
  "connection",
  "downloads",
] as const;

/** Every change counts at once, so there is nothing to save. */
export function SettingsPage({ networks }: { networks: readonly Network[] }) {
  const { t } = useTranslation("desktop");
  return (
    <>
      <div className="flex flex-col items-start gap-1">
        <Button
          kind="ghost"
          size="sm"
          icon={ChevronLeft}
          onClick={() => showPage("networks")}
          className="-ml-2"
        >
          {t("settings.back")}
        </Button>
        <PageHeader title={t("settings.title")} />
      </div>
      <ComputerCard />
      {networks.length === 0 ? null : (
        <Card title={t("settings.notifications")}>
          <p className="text-text-2">{t("settings.notify.hint")}</p>
          <ul className="mt-4 flex flex-col gap-4">
            {networks.map((network) => (
              <li
                key={network.id}
                className="border-border-subtle border-t pt-4"
              >
                <NetworkWishes network={network} />
              </li>
            ))}
          </ul>
        </Card>
      )}
    </>
  );
}

function ComputerCard() {
  const { t } = useTranslation("desktop");
  const failed = useFailureToast();
  const [settings, setSettings] = useState<AllSettings>();
  const read = useCallback(
    () => app.settings().then(setSettings, failed),
    [failed],
  );
  useEffect(() => void read(), [read]);
  if (settings === undefined) return null;
  // What did not go through goes back to what holds.
  const change = (change: Promise<void>) => change.catch(failed).then(read);
  return (
    <Card title={t("settings.computer")}>
      <div className="flex flex-col gap-4">
        <Switch
          label={t("settings.startWithComputer")}
          description={t("settings.startWithComputerHint")}
          checked={settings.startsWithComputer}
          onCheckedChange={(on) => void change(app.startWithComputer(on))}
        />
        <Switch
          label={t("settings.keepRunning")}
          description={t("settings.keepRunningHint")}
          checked={settings.keepRunning}
          onCheckedChange={(keepRunning) =>
            void change(app.changeSettings({ keepRunning }))
          }
        />
        <p className="text-meta text-text-3">
          {t("settings.version", { version: settings.version })}
        </p>
      </div>
    </Card>
  );
}

function NetworkWishes({ network }: { network: Network }) {
  const { t } = useTranslation("desktop");
  const failed = useFailureToast();
  const { id, name, wishes } = network;
  const wish = (kind: keyof Wishes, on: boolean) =>
    void app.wish(id, kind, on).catch(failed);
  return (
    <div className="flex flex-col gap-3">
      <Switch
        label={name}
        checked={wishes.on}
        onCheckedChange={(on) => wish("on", on)}
      />
      {wishes.on ? (
        <div className="ml-12 flex flex-wrap gap-x-6 gap-y-2">
          {KINDS.map((kind) => (
            <Checkbox
              key={kind}
              label={t(`settings.notify.${kind}`)}
              checked={wishes[kind]}
              onCheckedChange={(checked) => wish(kind, checked === true)}
            />
          ))}
        </div>
      ) : null}
    </div>
  );
}
