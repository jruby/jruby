require 'jruby'

describe "Regexp.linear_time? on JRuby" do
  it "returns false when only per-attempt memoization is available" do
    regexp = /\Acolou?r\z/

    expect(JRuby.reference(regexp).getPattern.supportsMatchMemoization).to be(true)
    expect(Regexp.linear_time?(regexp)).to be(false)
    expect(Regexp.linear_time?(regexp.source, regexp.options)).to be(false)
    expect(regexp.match?("colour")).to be(true)
    expect(regexp.match?("collar")).to be(false)
  end
end
