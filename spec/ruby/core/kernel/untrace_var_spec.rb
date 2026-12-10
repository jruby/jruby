require_relative '../../spec_helper'
require_relative 'fixtures/classes'

describe "Kernel#untrace_var" do
  before :each do
    $Kernel_untrace_var_global = nil
  end

  after :each do
    untrace_var :$Kernel_untrace_var_global

    $Kernel_untrace_var_global = nil
  end

  it "is a private method" do
    Kernel.private_instance_methods(false).should.include?(:untrace_var)
  end

  it "removes all traces and returns the removed commands, most recently added first, when no command is given" do
    captured = []
    first = proc { captured << :first }
    second = proc { captured << :second }
    trace_var :$Kernel_untrace_var_global, first
    trace_var :$Kernel_untrace_var_global, second

    untrace_var(:$Kernel_untrace_var_global).should == [second, first]

    $Kernel_untrace_var_global = 'foo'
    captured.should == []
  end

  it "removes all traces when the command is nil" do
    command = proc { }
    trace_var :$Kernel_untrace_var_global, command

    untrace_var(:$Kernel_untrace_var_global, nil).should == [command]
    untrace_var(:$Kernel_untrace_var_global).should == []
  end

  it "returns an empty Array when no command is given and there are no traces" do
    untrace_var(:$Kernel_untrace_var_global).should == []
  end

  it "removes the traces of a global variable that has not been assigned" do
    command = proc { }
    trace_var :$Kernel_untrace_var_unassigned, command

    untrace_var(:$Kernel_untrace_var_unassigned).should == [command]
  end

  it "removes the given command and returns it in an Array" do
    captured = []
    first = proc { captured << :first }
    second = proc { captured << :second }
    trace_var :$Kernel_untrace_var_global, first
    trace_var :$Kernel_untrace_var_global, second

    untrace_var(:$Kernel_untrace_var_global, first).should == [first]

    $Kernel_untrace_var_global = 'foo'
    captured.should == [:second]
  end

  it "returns nil when the given command is not a trace of the variable" do
    trace_var :$Kernel_untrace_var_global, proc { }

    untrace_var(:$Kernel_untrace_var_global, proc { }).should == nil
  end

  it "removes all traces and returns the removed commands, most recently added first, when no command is given" do
    captured = []
    first = proc { captured << :first }
    second = proc { captured << :second }
    trace_var :$Kernel_untrace_var_global, first
    trace_var :$Kernel_untrace_var_global, second

    untrace_var(:$Kernel_untrace_var_global).should == [second, first]

    $Kernel_untrace_var_global = 'foo'
    captured.should == []
  end

  it "removes all traces when the command is nil" do
    command = proc { }
    trace_var :$Kernel_untrace_var_global, command

    untrace_var(:$Kernel_untrace_var_global, nil).should == [command]
    untrace_var(:$Kernel_untrace_var_global).should == []
  end

  it "returns an empty Array when no command is given and there are no traces" do
    untrace_var(:$Kernel_untrace_var_global).should == []
  end

  it "removes the traces of a global variable that has not been assigned" do
    command = proc { }
    trace_var :$Kernel_untrace_var_unassigned, command

    untrace_var(:$Kernel_untrace_var_unassigned).should == [command]
  end

  it "removes the given command and returns it in an Array" do
    captured = []
    first = proc { captured << :first }
    second = proc { captured << :second }
    trace_var :$Kernel_untrace_var_global, first
    trace_var :$Kernel_untrace_var_global, second

    untrace_var(:$Kernel_untrace_var_global, first).should == [first]

    $Kernel_untrace_var_global = 'foo'
    captured.should == [:second]
  end

  it "returns nil when the given command is not a trace of the variable" do
    trace_var :$Kernel_untrace_var_global, proc { }

    untrace_var(:$Kernel_untrace_var_global, proc { }).should == nil
  end
end

describe "Kernel.untrace_var" do
  it "is a public method" do
    Kernel.public_methods(false).should.include?(:untrace_var)
  end
end
