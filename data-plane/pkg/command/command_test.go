package command

import (
	"errors"
	"fmt"
	"testing"
)

func TestOnlyFinalErrorsKeepAJobFromTryingAgain(t *testing.T) {
	cause := errors.New("the bucket is empty")
	if got := status(cause); got != 1 {
		t.Errorf("a plain error ends with status %d, want 1", got)
	}
	final := fmt.Errorf("backing up: %w", Final(cause))
	if got := status(final); got != FinalStatus {
		t.Errorf("a final error ends with status %d, want %d", got, FinalStatus)
	}
	if !errors.Is(final, cause) || final.Error() != "backing up: the bucket is empty" {
		t.Errorf("a final error hides its cause: %v", final)
	}
}

func TestSubcommand(t *testing.T) {
	tests := []struct {
		name    string
		args    []string
		want    string
		wantErr string
	}{
		{"a known subcommand", []string{"load"}, "load", ""},
		{"none", nil, "", "usage: loader <load|agent>"},
		{"an unknown one", []string{"push"}, "", "usage: loader <load|agent>"},
		{"too many", []string{"load", "agent"}, "", "usage: loader <load|agent>"},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			got, err := Subcommand("loader", test.args, "load", "agent")
			if got != test.want || (err == nil) != (test.wantErr == "") || err != nil && err.Error() != test.wantErr {
				t.Errorf("Subcommand(%v) = %q, %v", test.args, got, err)
			}
		})
	}
}
