require_relative '../../spec_helper'
require_relative 'fixtures/common'

describe "Exception#inspect" do
  it "returns '#<Exception: Exception>' when no message given" do
    Exception.new.inspect.should == "#<Exception: Exception>"
  end

  it "keeps message encoding" do
    Exception.new('å').inspect.should == "#<Exception: å>"
  end

  it "includes #to_s when the result is non-empty" do
    ExceptionSpecs::OverrideToS.new.inspect.should == "#<ExceptionSpecs::OverrideToS: this is from #to_s>"
  end

  it "returns the class name when #to_s returns an empty string" do
    ExceptionSpecs::EmptyToS.new.inspect.should == "ExceptionSpecs::EmptyToS"
  end

  it "returns the derived class name with a subclassed Exception" do
    ExceptionSpecs::UnExceptional.new.inspect.should == "#<ExceptionSpecs::UnExceptional: ExceptionSpecs::UnExceptional>"
  end

  it "returns the class name and not the singleton class when the exception has a singleton class" do
    exception = RuntimeError.new("message")
    def exception.extra; end
    exception.inspect.should == "#<RuntimeError: message>"

    exception = RuntimeError.new("multi\nline")
    exception.singleton_class
    exception.inspect.should == '#<RuntimeError:"multi\nline">'
  end

  it "returns the class name and not the singleton class when #to_s returns an empty string and the exception has a singleton class" do
    exception = ExceptionSpecs::EmptyToS.new
    exception.singleton_class
    exception.inspect.should == "ExceptionSpecs::EmptyToS"
  end
end
