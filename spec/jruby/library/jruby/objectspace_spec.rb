require 'jruby'
require 'stringio'

describe "JRuby.objectspace=" do
  before :each do
    @objectspace = JRuby.objectspace
    @deprecated = Warning[:deprecated]
    @stderr, $stderr = $stderr, StringIO.new
  end

  after :each do
    Warning[:deprecated] = false
    JRuby.objectspace = @objectspace
    Warning[:deprecated] = @deprecated
    $stderr = @stderr
  end

  [true, false].each do |value|
    it "warns that it is deprecated when set to #{value}" do
      Warning[:deprecated] = true
      JRuby.objectspace = value
      expect($stderr.string).to include("JRuby.objectspace= is deprecated; pass -X+O")
      expect(JRuby.objectspace).to eq(value)
    end
  end

  it "does not warn about deprecation when deprecation warnings are off" do
    Warning[:deprecated] = false
    JRuby.objectspace = true
    expect($stderr.string).not_to include("deprecated")
  end
end
