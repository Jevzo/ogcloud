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
		os.Exit(status(err))
	}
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
