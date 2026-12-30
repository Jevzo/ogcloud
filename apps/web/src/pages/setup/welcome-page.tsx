import type { GroupViewType } from "@ogcloud/api-client";
import {
  getGroupListQueryKey,
  getNetworkGetQueryKey,
  getOverviewGetQueryKey,
  useGroupCreate,
  useGroupList,
  useMeGet,
  useNetworkAcceptEula,
  useNetworkGet,
  useRuntimeList,
} from "@ogcloud/api-client/react";
import {
  Button,
  Checkbox,
  CheckedForm,
  FieldProblem,
  Loading,
  Note,
  useCheck,
  useToast,
} from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { Navigate, useNavigate } from "@tanstack/react-router";
import { CircleCheck, Layers } from "lucide-react";
import { useId, useState } from "react";
import { Trans, useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { loadFailure, useFailureToast, useSend } from "../../errors.ts";
import { EulaLink } from "../../links.tsx";
import { LoadFailed } from "../../load-failed.tsx";
import { isOwner } from "../../permissions.ts";
import { invalidatePaths } from "../../queries.ts";
import { newGroupSettings } from "../groups/group-defaults.ts";
import { SetupFrame, StepActions, StepHeading } from "./setup-frame.tsx";

/** The groups a network needs to take its first players: a proxy and the lobby they land in. */
const STARTERS: readonly { id: "proxy" | "lobby"; type: GroupViewType }[] = [
  { id: "proxy", type: "PROXY" },
  { id: "lobby", type: "DYNAMIC" },
];

/** The new owner's last setup steps, signed in: the Minecraft EULA (D-0046, D-0100) and the starter groups. */
export function WelcomePage() {
  const { t } = useTranslation("web");
  const me = useMeGet();
  const [step, setStep] = useState<"eula" | "groups">("eula");
  if (me.data === undefined) {
    const failure = loadFailure(me, t);
    return (
      <SetupFrame step="eula">
        {failure === undefined ? null : <LoadFailed failure={failure} />}
      </SetupFrame>
    );
  }
  if (!isOwner(me.data.data)) return <Navigate to="/" />;
  return (
    <SetupFrame step={step}>
      {step === "eula" ? (
        <EulaStep onNext={() => setStep("groups")} />
      ) : (
        <GroupsStep />
      )}
    </SetupFrame>
  );
}

function EulaStep({ onNext }: { onNext: () => void }) {
  const { t } = useTranslation("web");
  const queries = useQueryClient();
  const network = useNetworkGet();
  const [agreed, setAgreed] = useState(false);
  const accept = useNetworkAcceptEula();
  const send = useSend(() => accept.mutateAsync(), {
    onDone: () => {
      void invalidatePaths(queries, [
        getNetworkGetQueryKey()[0],
        getOverviewGetQueryKey()[0],
      ]);
      onNext();
    },
  });
  const check = useCheck(
    { agreed: agreed ? undefined : t("setup.eula.missing") },
    () => void send(undefined),
  );
  const missing = check.marked.agreed;
  const problemId = useId();
  const acceptedAt = network.data?.data.eulaAcceptedAt ?? null;
  const failure =
    network.data === undefined ? loadFailure(network, t) : undefined;

  return (
    <>
      <StepHeading
        title={t("setup.eula.title")}
        description={t("setup.eula.description")}
      />
      <EulaLink />
      {/* Until the settings arrive the step cannot tell whether the EULA is accepted (D-0228). */}
      {failure !== undefined ? (
        <LoadFailed failure={failure} />
      ) : (
        <Loading when={network.isPending}>
          {acceptedAt === null ? (
            <CheckedForm check={check} className="flex flex-col gap-4">
              <Checkbox
                label={t("setup.eula.agree")}
                description={t("setup.eula.agreeHint")}
                checked={agreed}
                onCheckedChange={(checked) => setAgreed(checked === true)}
                aria-invalid={missing === undefined ? undefined : true}
                aria-describedby={missing === undefined ? undefined : problemId}
              />
              {missing === undefined ? null : (
                <FieldProblem id={problemId}>{missing}</FieldProblem>
              )}
              <StepActions>
                <Button type="submit" kind="primary" loading={accept.isPending}>
                  {t("setup.eula.accept")}
                </Button>
              </StepActions>
            </CheckedForm>
          ) : (
            <>
              <Note tone="success" icon={CircleCheck}>
                <Trans
                  t={t}
                  i18nKey="setup.eula.accepted"
                  components={{ ago: <Ago at={acceptedAt} className="" /> }}
                />
              </Note>
              <StepActions>
                <Button kind="primary" onClick={onNext}>
                  {t("actions.continue")}
                </Button>
              </StepActions>
            </>
          )}
        </Loading>
      )}
    </>
  );
}

function GroupsStep() {
  const { t } = useTranslation("web");
  const toast = useToast();
  const failed = useFailureToast();
  const navigate = useNavigate();
  const queries = useQueryClient();
  const groups = useGroupList();
  const runtime = useRuntimeList();
  const create = useGroupCreate();
  const existing = new Set((groups.data?.data ?? []).map((group) => group.id));
  const missing = STARTERS.filter((starter) => !existing.has(starter.id));
  const [chosen, setChosen] = useState<ReadonlySet<string>>(
    () => new Set(STARTERS.map((starter) => starter.id)),
  );
  const [creating, setCreating] = useState(false);
  const profiles = runtime.data?.data ?? [];
  const runtimeOf = (type: GroupViewType) => {
    const { profileId } = newGroupSettings(type, profiles);
    return profiles.find(({ id }) => id === profileId)?.name;
  };
  const finish = () => {
    toast({ message: t("setup.groups.ready") });
    void navigate({ to: "/" });
  };

  const failure =
    (groups.data === undefined ? loadFailure(groups, t) : undefined) ??
    (runtime.data === undefined ? loadFailure(runtime, t) : undefined);

  const toCreate = missing.filter((candidate) => chosen.has(candidate.id));
  const createChosen = async () => {
    setCreating(true);
    try {
      for (const starter of toCreate) {
        await create.mutateAsync({
          data: {
            id: starter.id,
            type: starter.type,
            settings: newGroupSettings(starter.type, profiles),
          },
        });
      }
      finish();
    } catch (error) {
      failed(error);
    } finally {
      // Also after a partial failure, so a retry skips the groups that were created.
      await invalidatePaths(queries, [
        getGroupListQueryKey()[0],
        getOverviewGetQueryKey()[0],
      ]);
      setCreating(false);
    }
  };

  return (
    <>
      <StepHeading
        title={t("setup.groups.title")}
        description={t("setup.groups.description")}
      />
      {/* Until the groups arrive the step cannot tell which starters exist (D-0228). */}
      {failure !== undefined ? (
        <LoadFailed failure={failure} />
      ) : (
        <Loading when={groups.isPending || runtime.isPending}>
          <div className="flex flex-col gap-3">
            {STARTERS.map((starter) => (
              <div
                key={starter.id}
                className="flex items-start gap-3 rounded-control border border-border-subtle p-3"
              >
                <Layers
                  aria-hidden="true"
                  size={18}
                  className="mt-0.5 shrink-0 text-text-2"
                />
                <Checkbox
                  className="flex-1"
                  label={t(`setup.groups.${starter.id}`, {
                    runtime: runtimeOf(starter.type),
                  })}
                  description={
                    existing.has(starter.id)
                      ? t("setup.groups.exists")
                      : t(`setup.groups.${starter.id}Hint`)
                  }
                  checked={existing.has(starter.id) || chosen.has(starter.id)}
                  disabled={existing.has(starter.id)}
                  onCheckedChange={(checked) =>
                    setChosen((current) => {
                      const next = new Set(current);
                      if (checked === true) next.add(starter.id);
                      else next.delete(starter.id);
                      return next;
                    })
                  }
                />
              </div>
            ))}
          </div>
          <p className="text-small text-text-3">{t("setup.groups.later")}</p>
          <StepActions>
            {toCreate.length === 0 ? (
              <Button kind="primary" onClick={finish}>
                {t("setup.groups.finish")}
              </Button>
            ) : (
              <>
                <Button kind="ghost" onClick={finish}>
                  {t("setup.groups.skip")}
                </Button>
                <Button
                  kind="primary"
                  loading={creating}
                  disabled={profiles.length === 0}
                  onClick={() => void createChosen()}
                >
                  {t("setup.groups.create")}
                </Button>
              </>
            )}
          </StepActions>
        </Loading>
      )}
    </>
  );
}
