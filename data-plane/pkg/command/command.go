// Package command runs the one-shot commands (bootstrap, template-loader, backup), as package service runs the
// long-running ones.
package command

import (
	"errors"
	"fmt"
	"os"
	"slices"
	"strings"
)

// terminationLog is where Kubernetes reads why a container ended; the pod's status then says it, logs gone or not.
const terminationLog = "/dev/termination-log"

// FinalStatus is the exit status of a Final error, on which the chart's Jobs give up instead of trying again.
const FinalStatus = 3

type finalError struct{ error }

func (e finalError) Unwrap() error { return e.error }

// Final marks err as one that a second try would only hide.
func Final(err error) error { return finalError{err} }

// Main runs run with the command's arguments; an error ends the process with "<component>: <error>" and its status.
func Main(component string, run func(args []string) error) {
	if err := run(os.Args[1:]); err != nil {
		fmt.Fprintln(os.Stderr, component+":", err)
		explain(terminationLog, err)
		os.Exit(status(err))
	}
}

// explain leaves the error in log. Outside a container there is none, and stderr has the error anyway.
func explain(log string, err error) {
	file, openErr := os.OpenFile(log, os.O_WRONLY|os.O_TRUNC, 0) //nolint:gosec // G304: a constant, or a test's file.
	if openErr != nil {
		return
	}
	_, _ = file.WriteString(err.Error())
	_ = file.Close()
}

func status(err error) int {
	if errors.As(err, new(finalError)) {
		return FinalStatus
	}
	return 1
}

// Subcommand is args' only argument when it names one of subcommands.
func Subcommand(component string, args []string, subcommands ...string) (string, error) {
	if len(args) != 1 || !slices.Contains(subcommands, args[0]) {
		return "", fmt.Errorf("usage: %s <%s>", component, strings.Join(subcommands, "|"))
	}
	return args[0], nil
}
