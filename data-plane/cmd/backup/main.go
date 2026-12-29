// Command backup keeps template versions and the files on moderation cases in the backup target (D-0166): `templates`
// copies new ones and prunes copies whose source has been gone for the retention (an hourly CronJob, D-0186),
// `restore-templates` copies them back into a restored cluster, once, and `bring-templates-back` into any whose data
// bucket lost them.
package main

import (
	"context"
	"errors"
	"log/slog"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/jevzo/ogcloud/data-plane/backup"
	"github.com/jevzo/ogcloud/data-plane/pkg/command"
	"github.com/jevzo/ogcloud/data-plane/pkg/config"
	"github.com/jevzo/ogcloud/data-plane/pkg/logging"
	"github.com/jevzo/ogcloud/data-plane/pkg/objects"
)

const (
	component = "backup"
	// D-0043's backup retention.
	defaultRetentionDays = 14
	runTimeout           = 2 * time.Hour
	restoreCheckInterval = 10 * time.Second
)

func main() {
	command.Main(component, run)
}

func run(args []string) error {
	subcommand, err := command.Subcommand(component, args, "templates", "restore-templates", "bring-templates-back")
	if err != nil {
		return err
	}
	env := config.FromEnvironment()
	data := backup.NewBucket(objects.FromConfig(env))
	target := backup.NewBucket(objects.FromConfigPrefix(env, "OGCLOUD_BACKUP_S3"))
	retention := time.Duration(env.Int("OGCLOUD_BACKUP_RETENTION_DAYS", defaultRetentionDays)) * 24 * time.Hour
	timeout := env.Duration("OGCLOUD_BACKUP_TIMEOUT", runTimeout)
	restoredAs := env.String("OGCLOUD_BACKUP_RESTORED_AS", "")
	logLevel := env.String("OGCLOUD_LOG_LEVEL", "info")
	if err := env.Err(); err != nil {
		return err
	}
	logger, err := logging.New(os.Stdout, component, logLevel)
	if err != nil {
		return err
	}
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGTERM, os.Interrupt)
	defer stop()
	ctx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()

	if subcommand == "templates" && restoredAs != "" {
		if err := backup.AwaitRestore(ctx, target, restoredAs, restoreCheckInterval); err != nil {
			return err
		}
	}
	cluster := backup.Cluster{Data: data, Target: target, Logger: logger}
	var result backup.Result
	switch subcommand {
	case "templates":
		result, err = cluster.BackUp(ctx, time.Now(), retention)
	case "restore-templates":
		result, err = cluster.Restore(ctx, restoredAs)
	default:
		result, err = cluster.BringBack(ctx)
	}
	if errors.Is(err, backup.ErrSourceLost) {
		// What was just copied would let a second try pass, and nobody would hear of the loss (D-0298).
		return command.Final(err)
	}
	if err != nil {
		return err
	}
	logger.Info("templates "+subcommand+" done", slog.Int("copied", result.Copied), slog.Int("marked", result.Marked),
		slog.Int("pruned", result.Pruned))
	return nil
}
